/*
 * Copyright 2026 The Chromium Authors. All rights reserved.
 * Use of this source code is governed by a BSD-style license that can be
 * found in the LICENSE file.
 */
package com.jetbrains.lang.dart.lsp

import com.google.gson.JsonObject
import com.intellij.execution.ExecutionException
import com.intellij.ide.util.PropertiesComponent
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.serviceIfCreated
import com.intellij.openapi.project.BaseProjectDirectories.Companion.getBaseDirectories
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.roots.libraries.LibraryTablesRegistrar
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.newvfs.impl.VfsRootAccess
import com.intellij.platform.dartlsp.api.Lsp4jServer
import com.intellij.platform.dartlsp.api.LspCommunicationChannel
import com.intellij.platform.dartlsp.api.LspServer
import com.intellij.platform.dartlsp.api.LspServerDescriptor
import com.intellij.platform.dartlsp.api.LspServerManager
import com.intellij.platform.dartlsp.api.LspServerManagerListener
import com.intellij.platform.dartlsp.api.LspServerState
import com.intellij.platform.dartlsp.api.LspServerSupportProvider
import com.intellij.platform.dartlsp.api.customization.LspCodeActionsSupport
import com.intellij.platform.dartlsp.api.customization.LspCommandsSupport
import com.intellij.platform.dartlsp.api.customization.LspCompletionSupport
import com.intellij.platform.dartlsp.api.customization.LspDiagnosticsSupport
import com.intellij.platform.dartlsp.api.customization.LspDocumentSymbolSupport
import com.intellij.platform.dartlsp.api.customization.LspFindReferencesSupport
import com.intellij.platform.dartlsp.api.customization.LspFormattingSupport
import com.intellij.platform.dartlsp.api.customization.LspGoToDefinitionSupport
import com.intellij.platform.dartlsp.api.customization.LspGoToImplementationSupport
import com.intellij.platform.dartlsp.api.customization.LspOptimizeImportsSupport
import com.intellij.platform.dartlsp.api.customization.LspRenameSupport
import com.intellij.platform.dartlsp.api.customization.LspSemanticTokensSupport
import com.intellij.platform.dartlsp.api.customization.LspSignatureHelpSupport
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.replaceService
import com.intellij.ui.components.JBCheckBox
import com.jetbrains.lang.dart.DartBundle
import com.jetbrains.lang.dart.DartCodeInsightFixtureTestCase
import com.jetbrains.lang.dart.DartSettingsAnalyticsService
import com.jetbrains.lang.dart.SettingsReportInfo
import com.jetbrains.lang.dart.analyzer.DartAnalysisServerService
import com.jetbrains.lang.dart.buildSettingsData
import com.jetbrains.lang.dart.highlight.DartSyntaxHighlighterColors
import com.jetbrains.lang.dart.ide.actions.DartPubActionBase
import com.jetbrains.lang.dart.ide.errorTreeView.DartProblemsView
import com.jetbrains.lang.dart.sdk.DartConfigurable
import com.jetbrains.lang.dart.sdk.DartSdk
import com.jetbrains.lang.dart.sdk.DartSdkLibUtil
import com.jetbrains.lang.dart.sdk.DartSdkUtil
import org.dartlang.analysis.server.protocol.AnalysisError
import org.dartlang.analysis.server.protocol.Location
import org.eclipse.lsp4j.InitializeResult
import org.eclipse.lsp4j.services.WorkspaceService
import java.io.File
import java.lang.reflect.Proxy
import java.util.concurrent.Callable
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

class DartFullLspModeTest : DartCodeInsightFixtureTestCase() {

    override fun tearDown() {
        try {
            DartFullLspMode.enabledInTests = null
            DartPubActionBase.setIsInProgress(false)
            PropertiesComponent.getInstance(project).unsetValue("dart.lsp.experimental.enabled")
            project.serviceIfCreated<DartLspConfigurationSync>()?.serverStopped()
            project.serviceIfCreated<DartSettingsAnalyticsService>()?.resetForTests()
            project.serviceIfCreated<DartProblemsView>()?.let {
                it.clearNotifications()
                it.clearAll()
            }
        } catch (e: Throwable) {
            addSuppressedException(e)
        } finally {
            super.tearDown()
        }
    }

    fun testUnitTestModeDefaultsToDisabledAndRespectsOverride() {
        DartFullLspMode.enabledInTests = null
        assertFalse(DartFullLspMode.isEnabled())

        DartFullLspMode.enabledInTests = true
        assertTrue(DartFullLspMode.isEnabled())

        DartFullLspMode.enabledInTests = false
        assertFalse(DartFullLspMode.isEnabled())
    }

    fun testDescriptorFullLspModeConfigurationAndFeatureGates() {
        DartConfigurable.setExperimentalLspFeaturesEnabled(project, false)
        assertFalse(DartConfigurable.isExperimentalLspFeaturesSettingEnabled(project))

        DartFullLspMode.enabledInTests = true

        assertFalse(DartConfigurable.isExperimentalLspFeaturesSettingEnabled(project))
        assertTrue(DartConfigurable.isExperimentalLspFeaturesEnabled(project))
        assertTrue(DartConfigurable.isLspCodeActionsEnabled(project))
        assertTrue(DartAnalysisServerService.isLspNavigationEnabled(project))
        assertTrue(DartAnalysisServerService.isLspCompletionEnabled(project))
        assertTrue(DartAnalysisServerService.isLspRenameEnabled(project))
        assertTrue(DartAnalysisServerService.isLspPublishDiagnosticsEnabled(project))
        assertTrue(DartAnalysisServerService.isLspInlayHintsEnabled(project))
        assertTrue(DartAnalysisServerService.isLspReferencesEnabled(project))
        assertTrue(DartAnalysisServerService.isLspClosingLabelsEnabled(project))
        assertTrue(DartAnalysisServerService.isLspHighlightingEnabled(project))
        assertTrue(DartAnalysisServerService.isLspHighlightingActive(project))
        assertTrue(DartAnalysisServerService.isLspCodeActionsEnabled(project))
        assertFalse(DartAnalysisServerService.isLegacyNavigationNeeded(project))
        assertFalse(DartAnalysisServerService.getInstance(project).serverReadyForRequest())

        val sdk = requireNotNull(DartSdk.getDartSdk(project))
        val descriptor = DartLspServerDescriptor(project)
        assertTrue(descriptor.isFullLsp)
        assertEquals("Dart Analysis Server", descriptor.presentableName)
        assertEquals(LspCommunicationChannel.StdIO, descriptor.lspCommunicationChannel)
        assertEquals(sdk.homePath, descriptor.sdkHomePath)
        assertEquals(sdk.version, descriptor.sdkVersion)

        val custom = descriptor.lspCustomization
        assertTrue(custom.goToDefinitionCustomizer is LspGoToDefinitionSupport)
        assertTrue(custom.goToImplementationCustomizer is LspGoToImplementationSupport)
        assertTrue(custom.completionCustomizer is LspCompletionSupport)
        assertTrue(custom.semanticTokensCustomizer is LspSemanticTokensSupport)
        assertTrue(custom.diagnosticsCustomizer is LspDiagnosticsSupport)
        assertTrue(custom.codeActionsCustomizer is LspCodeActionsSupport)
        assertTrue(custom.commandsCustomizer is LspCommandsSupport)
        assertTrue(custom.formattingCustomizer is LspFormattingSupport)
        assertTrue(custom.findReferencesCustomizer is LspFindReferencesSupport)
        assertTrue(custom.optimizeImportsCustomizer is LspOptimizeImportsSupport)
        assertTrue(custom.inlayHintCustomizer is DartLspInlayHintSupport)
        assertTrue(custom.signatureHelpCustomizer is LspSignatureHelpSupport)
        assertTrue(custom.documentSymbolCustomizer is LspDocumentSymbolSupport)
        assertTrue(custom.renameCustomizer is LspRenameSupport)

        DartFullLspMode.enabledInTests = false
        val bridgeDescriptor = DartLspServerDescriptor(project)
        assertFalse(bridgeDescriptor.isFullLsp)
        assertEquals("Dart (Bridge)", bridgeDescriptor.presentableName)
        assertTrue(bridgeDescriptor.lspCommunicationChannel is LspCommunicationChannel.Socket)
    }

    fun testDescriptorUsesComputeRootsInFullLspModeAndBaseDirsInBridgeMode() {
        val localRoot = addLocalContentRoot(FileUtil.createTempDirectory("dart-full-lsp-root", null, true))

        DartFullLspMode.enabledInTests = false
        assertEquals(project.getBaseDirectories().toList(), DartLspServerDescriptor(project).roots.toList())

        DartFullLspMode.enabledInTests = true
        val fullLspRoots = DartLspServerDescriptor(project).roots.toList()
        assertTrue("Expected $localRoot in $fullLspRoots", fullLspRoots.contains(localRoot))
        assertTrue(fullLspRoots.all { it.isInLocalFileSystem })
    }

    fun testDescriptorCreateCommandLineInheritsWorkingDirectory() {
        val sdkDir = createFakeSdkDir()
        val sdkPath = FileUtil.toSystemIndependentName(sdkDir.absolutePath)
        VfsRootAccess.allowRootAccess(testRootDisposable, sdkDir.absolutePath)
        LocalFileSystem.getInstance().refreshAndFindFileByIoFile(sdkDir)
        ApplicationManager.getApplication().runWriteAction {
            Disposer.register(
                testRootDisposable,
                DartSdkLibUtil.configureDartSdkAndReturnUndoingDisposable(project, sdkPath),
            )
        }

        DartFullLspMode.enabledInTests = true
        val descriptor = DartLspServerDescriptor(project)
        val cmd = computeOffEdt { descriptor.createCommandLine() }
        assertEquals(FileUtil.toSystemDependentName(DartSdkUtil.getDartExePath(sdkPath)), cmd.exePath)
        assertTrue(cmd.parametersList.parameters.contains("language-server"))
        assertTrue(cmd.parametersList.parameters.contains("--protocol=lsp"))
        assertNull("Server should inherit IDE working directory", cmd.workDirectory)
    }

    fun testDescriptorCreateCommandLineThrowsWhenSdkMissing() {
        val libTable = LibraryTablesRegistrar.getInstance().getLibraryTable(project)
        val existing = libTable.getLibraryByName(DartSdk.DART_SDK_LIB_NAME)
        if (existing != null) {
            // DartCodeInsightFixtureTestCase re-creates the SDK library per test and its undo
            // disposable skips already-disposed libraries, so removing it here avoids leaking a
            // second untracked library into the shared light project.
            ApplicationManager.getApplication().runWriteAction { libTable.removeLibrary(existing) }
        }

        DartFullLspMode.enabledInTests = true
        try {
            computeOffEdt { DartLspServerDescriptor(project).createCommandLine() }
            fail("Expected ExecutionException when Dart SDK is not configured")
        } catch (e: ExecutionException) {
            assertTrue("Unexpected message: ${e.message}", e.message.orEmpty().contains("Dart SDK is not configured"))
        }
    }

    fun testWorkspaceConfigurationIncludesAnalysisExcludedFoldersOnlyInFullLspMode() {
        DartFullLspMode.enabledInTests = false
        val bridgeSection = DartLspWorkspaceConfiguration.buildDartSection(project)
        assertFalse(bridgeSection.has(DartLspWorkspaceConfiguration.ANALYSIS_EXCLUDED_FOLDERS_KEY))

        DartFullLspMode.enabledInTests = true
        val fullSection = DartLspWorkspaceConfiguration.buildDartSection(project)
        val folders = fullSection.getAsJsonArray(DartLspWorkspaceConfiguration.ANALYSIS_EXCLUDED_FOLDERS_KEY)
        assertNotNull(folders)
        assertEquals(
            DartLspWorkspaceConfiguration.excludedFolders(project),
            folders.map { it.asString },
        )
    }

    fun testServerSupportProviderBehaviorByMode() {
        val dartFile = myFixture.addFileToProject("lib/app.dart", "void main() {}").virtualFile
        val textFile = myFixture.addFileToProject("README.txt", "hello").virtualFile
        val provider = DartLspServerSupportProvider()
        var startedDescriptor: LspServerDescriptor? = null
        val starter = object : LspServerSupportProvider.LspServerStarter {
            override fun ensureServerStarted(descriptor: LspServerDescriptor) {
                startedDescriptor = descriptor
            }
        }

        DartFullLspMode.enabledInTests = false
        provider.fileOpened(project, dartFile, starter)
        assertNull(startedDescriptor)
        assertEmpty(provider.createLspWidgetItems(project, dartFile))

        DartFullLspMode.enabledInTests = true
        assertTrue(DartLspService.canStartServer(project))
        provider.fileOpened(project, textFile, starter)
        assertNull(startedDescriptor)

        provider.fileOpened(project, dartFile, starter)
        val dartDescriptor = requireNotNull(startedDescriptor as? DartLspServerDescriptor) {
            "Expected DartLspServerDescriptor for Dart file in Full LSP mode"
        }
        assertTrue(dartDescriptor.isFullLsp)
        assertEquals(LspCommunicationChannel.StdIO, dartDescriptor.lspCommunicationChannel)

        DartFullLspMode.enabledInTests = false
        val bridgeDescriptor = DartLspServerDescriptor(project)
        assertNull(provider.createLspServerWidgetItem(createMockLspServer(bridgeDescriptor), dartFile))
        val widgetItem = requireNotNull(provider.createLspServerWidgetItem(createMockLspServer(dartDescriptor), dartFile))
        assertEquals("Dart Analysis Server", widgetItem.statusBarTooltip)
    }

    fun testServerListenerHandlesStopInitializeAndReplacementServer() {
        val fakeManager = installFakeLspServerManager()
        val problemsView = DartProblemsView.getInstance(project)
        val configSync = DartLspConfigurationSync.getInstance(project)
        val notificationsSent = AtomicInteger()

        DartFullLspMode.enabledInTests = true
        val descriptor = DartLspServerDescriptor(project)

        // Unexpected stop clears errors, resets config sync, and shows the termination notification.
        problemsView.updateErrorsForFile("/app.dart", listOf(createSampleError("/app.dart")))
        configSync.configurationSentToServer(JsonObject().apply { addProperty("lineLength", 120) })
        runOffEdt { descriptor.lspServerListener.serverStopped(shutdownNormally = false) }
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()

        assertTrue(problemsView.currentFilePathToErrors.isEmpty())
        assertEquals(DartBundle.message("analysis.server.terminated"), problemsView.notification?.title)

        // After serverStopped resets configSync, pushing before a new pull sends nothing.
        fakeManager.servers.add(createMockLspServer(descriptor, onDidChangeConfig = { notificationsSent.incrementAndGet() }))
        configSync.pushConfigurationIfChanged()
        assertEquals(0, notificationsSent.get())
        fakeManager.servers.clear()

        // serverInitialized clears the termination notification.
        runOffEdt { descriptor.lspServerListener.serverInitialized(InitializeResult()) }
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
        assertNull(problemsView.notification)

        // Normal stop clears errors without showing a notification.
        problemsView.updateErrorsForFile("/app.dart", listOf(createSampleError("/app.dart")))
        runOffEdt { descriptor.lspServerListener.serverStopped(shutdownNormally = true) }
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
        assertTrue(problemsView.currentFilePathToErrors.isEmpty())
        assertNull(problemsView.notification)

        // Late stop of an old server must not wipe errors owned by a running replacement server.
        val replacementDescriptor = DartLspServerDescriptor(project)
        fakeManager.servers.add(createMockLspServer(replacementDescriptor, state = LspServerState.Running))
        problemsView.updateErrorsForFile("/new.dart", listOf(createSampleError("/new.dart")))
        runOffEdt { descriptor.lspServerListener.serverStopped(shutdownNormally = true) }
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
        assertTrue(problemsView.currentFilePathToErrors.containsKey("/new.dart"))
    }

    fun testReconcileServerLifecycleAndPubInProgress() {
        val fakeManager = installFakeLspServerManager()
        DartFullLspMode.enabledInTests = true

        // Starts when no server is running.
        DartLspService.reconcileServer(project)
        assertEquals(1, fakeManager.started.size)
        assertEquals(0, fakeManager.stopCount.get())

        // Matching running server is kept even while a pub action is in progress.
        val activeDescriptor = fakeManager.started.single()
        fakeManager.servers.add(createMockLspServer(activeDescriptor, state = LspServerState.Running))
        DartPubActionBase.setIsInProgress(true)
        assertFalse(DartLspService.canStartServer(project))
        DartLspService.reconcileServer(project)
        assertEquals(0, fakeManager.stopCount.get())
        assertEquals(1, fakeManager.started.size)
        DartPubActionBase.setIsInProgress(false)

        // Crashed server is restarted.
        fakeManager.servers.clear()
        fakeManager.servers.add(createMockLspServer(activeDescriptor, state = LspServerState.ShutdownUnexpectedly))
        DartLspService.reconcileServer(project)
        assertEquals(1, fakeManager.stopCount.get())
        assertEquals(2, fakeManager.started.size)

        // Disabling Dart support stops the server without restarting it.
        fakeManager.servers.clear()
        fakeManager.servers.add(createMockLspServer(fakeManager.started.last(), state = LspServerState.Running))
        ApplicationManager.getApplication().runWriteAction {
            DartSdkLibUtil.disableDartSdk(listOf(module))
        }
        try {
            DartLspService.reconcileServer(project)
            assertTrue("Expected stopServers after disabling Dart support", fakeManager.stopCount.get() >= 2)
            assertEquals(2, fakeManager.started.size)
        } finally {
            DartFullLspMode.enabledInTests = false
            ApplicationManager.getApplication().runWriteAction {
                DartSdkLibUtil.enableDartSdk(module)
            }
        }
    }

    fun testConfigurableHidesExperimentalCheckboxAndPreservesSetting() {
        val fakeManager = installFakeLspServerManager()
        DartConfigurable.setExperimentalLspFeaturesEnabled(project, false)
        DartFullLspMode.enabledInTests = true

        val configurable = DartConfigurable(project)
        try {
            configurable.reset()
            val field = DartConfigurable::class.java.getDeclaredField("myExperimentalLspFeaturesCheckBox")
            field.isAccessible = true
            val checkBox = field.get(configurable) as JBCheckBox
            assertFalse("Experimental LSP checkbox must be hidden in Full LSP mode", checkBox.isVisible)
            assertFalse(configurable.isModified)

            configurable.apply()
            assertFalse(
                "Applying settings in Full LSP mode must not overwrite the persisted checkbox value",
                DartConfigurable.isExperimentalLspFeaturesSettingEnabled(project),
            )
            PlatformTestUtil.waitWithEventsDispatching(
                "Expected DartConfigurable.apply to reconcile the LSP server",
                { fakeManager.started.isNotEmpty() },
                10,
            )
        } finally {
            configurable.disposeUIResources()
        }
    }

    fun testAnnotatorPreservesLocalPsiAnnotationsWithoutStartingLegacyDas() {
        // Keep the real LspServerManagerImpl for highlighting while preventing fileOpened from spawning a server.
        DartPubActionBase.setIsInProgress(true)
        DartFullLspMode.enabledInTests = true
        myFixture.configureByText("sample.dart", "var x = true ? 'a\\nb' : #foo;")
        val infos = myFixture.doHighlighting()
        val keys = infos.mapNotNull { it.forcedTextAttributesKey }.toSet()

        assertTrue(keys.contains(DartSyntaxHighlighterColors.OPERATION_SIGN))
        assertTrue(keys.contains(DartSyntaxHighlighterColors.VALID_STRING_ESCAPE))
        assertTrue(keys.contains(DartSyntaxHighlighterColors.SYMBOL_LITERAL))
        assertFalse(DartAnalysisServerService.getInstance(project).isServerProcessActive)
    }

    fun testSettingsAnalyticsReportsFullLspModeAndPersistedSetting() {
        DartConfigurable.setExperimentalLspFeaturesEnabled(project, false)
        DartFullLspMode.enabledInTests = true

        val service = DartSettingsAnalyticsService.getInstance(project)
        service.resetForTests()
        val reports = CopyOnWriteArrayList<SettingsReportInfo>()
        service.reportForTests = { reports.add(it) }
        val job = requireNotNull(service.reportIfNeeded())
        PlatformTestUtil.waitWithEventsDispatching("Settings report did not finish", { job.isCompleted }, 10)

        val info = reports.single()
        assertFalse(info.experimentalLspFeaturesEnabled)
        assertTrue(info.fullLspModeEnabled)

        val data = buildSettingsData(project, info, productCode = "IU", pluginVersion = { null }).data
        assertEquals(false, data["experimentalLspFeaturesEnabled"])
        assertEquals(true, data["fullLspModeEnabled"])
    }

    private fun installFakeLspServerManager(): FakeLspServerManager {
        val fake = FakeLspServerManager()
        project.replaceService(LspServerManager::class.java, fake, testRootDisposable)
        return fake
    }

    private fun runOffEdt(action: () -> Unit) {
        computeOffEdt { action() }
    }

    private fun <T> computeOffEdt(action: () -> T): T {
        // Wrap in runCatching because executeOnPooledThread logs thrown exceptions via Logger.error.
        val future = ApplicationManager.getApplication().executeOnPooledThread(Callable { runCatching { action() } })
        PlatformTestUtil.waitWithEventsDispatching("Background task did not finish", { future.isDone }, 10)
        return future.get().getOrThrow()
    }

    private fun addLocalContentRoot(dir: File): VirtualFile {
        VfsRootAccess.allowRootAccess(testRootDisposable, dir.absolutePath)
        val vFile = requireNotNull(LocalFileSystem.getInstance().refreshAndFindFileByIoFile(dir))
        ModuleRootModificationUtil.addContentRoot(module, vFile)
        Disposer.register(testRootDisposable) {
            ModuleRootModificationUtil.updateModel(module) { model ->
                model.contentEntries.filter { it.file == vFile }.forEach(model::removeContentEntry)
            }
        }
        return vFile
    }

    private fun createFakeSdkDir(): File {
        val sdkDir = FileUtil.createTempDirectory("fake-dart-sdk", null, true)
        File(sdkDir, "version").writeText("3.14.0\n")
        File(sdkDir, "lib/core").mkdirs()
        File(sdkDir, "lib/core/core.dart").writeText("// stub\n")
        val exePath = FileUtil.toSystemDependentName(
            DartSdkUtil.getDartExePath(FileUtil.toSystemIndependentName(sdkDir.absolutePath)),
        )
        File(exePath).apply {
            parentFile.mkdirs()
            writeText("#!/bin/sh\n")
            setExecutable(true)
        }
        return sdkDir
    }

    private fun createSampleError(filePath: String): AnalysisError = AnalysisError(
        "ERROR",
        "COMPILE_TIME_ERROR",
        Location(filePath, 0, 1, 1, 1, 1, 2),
        "Sample error",
        null,
        "sample_code",
        null,
        null,
        false,
    )

    private fun createMockLspServer(
        descriptor: LspServerDescriptor,
        state: LspServerState = LspServerState.Running,
        onDidChangeConfig: () -> Unit = {},
    ): LspServer {
        val workspaceService = Proxy.newProxyInstance(
            WorkspaceService::class.java.classLoader,
            arrayOf(WorkspaceService::class.java),
        ) { _, method, _ ->
            if (method.name == "didChangeConfiguration") onDidChangeConfig()
            null
        } as WorkspaceService
        val lsp4jServer = Proxy.newProxyInstance(
            Lsp4jServer::class.java.classLoader,
            arrayOf(Lsp4jServer::class.java),
        ) { _, method, _ ->
            if (method.name == "getWorkspaceService") workspaceService else null
        } as Lsp4jServer
        return Proxy.newProxyInstance(
            LspServer::class.java.classLoader,
            arrayOf(LspServer::class.java),
        ) { proxy, method, args ->
            when (method.name) {
                "getDescriptor" -> descriptor
                "getProject" -> project
                "getState" -> state
                "getProviderClass" -> DartLspServerSupportProvider::class.java
                "sendNotification" -> {
                    @Suppress("UNCHECKED_CAST")
                    (args[0] as (Lsp4jServer) -> Unit).invoke(lsp4jServer)
                    null
                }
                "equals" -> proxy === args?.firstOrNull()
                "hashCode" -> System.identityHashCode(proxy)
                else -> null
            }
        } as LspServer
    }

    private class FakeLspServerManager : LspServerManager {
        val servers = CopyOnWriteArrayList<LspServer>()
        val started = CopyOnWriteArrayList<LspServerDescriptor>()
        val stopCount = AtomicInteger()

        override fun getServersForProvider(providerClass: Class<out LspServerSupportProvider>): Collection<LspServer> =
            servers.toList()

        override fun startServersIfNeeded(providerClass: Class<out LspServerSupportProvider>) {}

        override fun ensureServerStarted(
            providerClass: Class<out LspServerSupportProvider>,
            descriptor: LspServerDescriptor,
        ) {
            started.add(descriptor)
        }

        override fun stopServers(providerClass: Class<out LspServerSupportProvider>) {
            stopCount.incrementAndGet()
            servers.clear()
        }

        override fun stopAndRestartIfNeeded(providerClass: Class<out LspServerSupportProvider>) {
            stopServers(providerClass)
        }

        override fun addLspServerManagerListener(
            listener: LspServerManagerListener,
            parentDisposable: Disposable,
            sendEventsForExistingServers: Boolean,
        ) {}
    }
}
