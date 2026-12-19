/*
 * Copyright 2026 The Chromium Authors. All rights reserved.
 * Use of this source code is governed by a BSD-style license that can be
 * found in the LICENSE file.
 */
package com.jetbrains.lang.dart.ide.errorTreeView

import com.google.dart.server.AnalysisServerSocket
import com.google.dart.server.DartLspWorkspaceApplyEditRequestConsumer
import com.google.dart.server.ShowMessageRequestConsumer
import com.google.dart.server.internal.remote.ByteLineReaderStream
import com.google.dart.server.internal.remote.RemoteAnalysisServerImpl
import com.google.dart.server.internal.remote.RequestSink
import com.google.dart.server.internal.remote.ResponseStream
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.UserDataHolder
import com.intellij.openapi.util.UserDataHolderBase
import com.intellij.openapi.wm.RegisterToolWindowTask
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.ui.content.ContentFactory
import com.intellij.platform.dartlsp.api.Lsp4jServer
import com.intellij.platform.dartlsp.api.LspServer
import com.intellij.platform.dartlsp.api.LspServerManager
import com.intellij.platform.dartlsp.api.LspServerState
import com.intellij.testFramework.TestActionEvent
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.jetbrains.lang.dart.analyzer.DartAnalysisServerService
import com.jetbrains.lang.dart.lsp.DartLanguageServer
import it.unimi.dsi.fastutil.objects.Object2IntMap
import org.dartlang.analysis.server.protocol.AnalysisError
import org.dartlang.analysis.server.protocol.DartLspApplyWorkspaceEditParams
import org.dartlang.analysis.server.protocol.Location
import org.dartlang.analysis.server.protocol.MessageAction
import java.lang.reflect.Proxy
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class ReanalyzeDartSourcesActionTest : BasePlatformTestCase() {

    private var registeredToolWindow = false

    override fun setUp() {
        super.setUp()
        val toolWindowManager = ToolWindowManager.getInstance(project)
        val toolWindow = toolWindowManager.getToolWindow(DartProblemsView.TOOLWINDOW_ID)
            ?: toolWindowManager.registerToolWindow(RegisterToolWindowTask(id = DartProblemsView.TOOLWINDOW_ID)).also {
                registeredToolWindow = true
            }
        if (toolWindow.contentManager.contentCount == 0) {
            val panel = DartProblemsViewPanel(project, DartProblemsView.getInstance(project).presentationHelper)
            val content = ContentFactory.getInstance().createContent(panel, "", false)
            toolWindow.contentManager.addContent(content)
        }
    }

    override fun tearDown() {
        try {
            project.getServiceIfCreated(DartAnalysisServerService::class.java)?.setServer(null)
            project.getServiceIfCreated(DartProblemsView::class.java)?.clearAll()
            if (registeredToolWindow) {
                ToolWindowManager.getInstance(project).getToolWindow(DartProblemsView.TOOLWINDOW_ID)?.remove()
                registeredToolWindow = false
            }
        } finally {
            super.tearDown()
        }
    }

    fun testFullLspReanalyzeClearsProblemsViewSynchronouslyWithoutInstantiatingLegacyDas() {
        val problemsView = DartProblemsView.getInstance(project)
        problemsView.updateErrorsForFile("/test.dart", listOf(createSampleError("/test.dart")))
        assertTrue(problemsView.currentFilePathToErrors.containsKey("/test.dart"))

        val gateLatch = CountDownLatch(1)
        val requestStartedLatch = CountDownLatch(1)
        val reanalyzeCompletedLatch = CountDownLatch(1)
        val reanalyzeCalled = AtomicBoolean(false)
        val legacyGetServiceCalled = AtomicBoolean(false)

        val mockLangServer = createMockDartLanguageServer {
            reanalyzeCalled.set(true)
            CompletableFuture.completedFuture<Any?>(null)
        }
        val mockLspServer = createMockLspServer { sender ->
            requestStartedLatch.countDown()
            gateLatch.await(5, TimeUnit.SECONDS)
            val result = sender(mockLangServer).get(5, TimeUnit.SECONDS)
            reanalyzeCompletedLatch.countDown()
            result
        }
        val mockProject = createMockProject(
            servers = listOf(mockLspServer),
            legacyDasIfCreated = null,
            legacyGetServiceCalled = legacyGetServiceCalled,
        )

        val event = TestActionEvent.createTestEvent(SimpleDataContext.getSimpleContext(CommonDataKeys.PROJECT, mockProject))
        ReanalyzeDartSourcesAction().actionPerformed(event)

        // DartProblemsView must be cleared synchronously on EDT before the async LSP request finishes.
        assertTrue("Expected DartProblemsView to be cleared synchronously on EDT", problemsView.currentFilePathToErrors.isEmpty())
        assertTrue("Expected LSP reanalyze request to start", requestStartedLatch.await(5, TimeUnit.SECONDS))
        gateLatch.countDown()
        assertTrue("Expected LSP reanalyze request to complete", reanalyzeCompletedLatch.await(5, TimeUnit.SECONDS))

        assertTrue("Expected dart/reanalyze to be called on the LSP server", reanalyzeCalled.get())
        assertFalse("Full LSP mode must not instantiate legacy DartAnalysisServerService", legacyGetServiceCalled.get())
    }

    fun testFullLspFailureDoesNotFallBackToLegacyDas() {
        val requestAttemptedLatch = CountDownLatch(1)
        val whenCompleteCheckedLatch = CountDownLatch(1)
        val legacyGetServiceCalled = AtomicBoolean(false)

        val failingLspServer = createMockLspServer {
            requestAttemptedLatch.countDown()
            null
        }
        val mockProject = createMockProject(
            servers = listOf(failingLspServer),
            legacyDasIfCreated = null,
            legacyGetServiceCalled = legacyGetServiceCalled,
            onIsDisposed = {
                if (requestAttemptedLatch.count == 0L) {
                    whenCompleteCheckedLatch.countDown()
                }
            },
        )

        val event = TestActionEvent.createTestEvent(SimpleDataContext.getSimpleContext(CommonDataKeys.PROJECT, mockProject))
        ReanalyzeDartSourcesAction().actionPerformed(event)

        assertTrue("Expected LSP reanalyze attempt", requestAttemptedLatch.await(5, TimeUnit.SECONDS))
        assertTrue("Expected whenComplete callback to run", whenCompleteCheckedLatch.await(5, TimeUnit.SECONDS))
        assertFalse("Full LSP failure must not instantiate legacy DartAnalysisServerService", legacyGetServiceCalled.get())
    }

    fun testFallsBackToLegacyAnalysisReanalyzeWhenLspFailsAndLegacyDasIsActive() {
        val das = DartAnalysisServerService.getInstance(project)
        val legacyReanalyzeLatch = CountDownLatch(1)
        val originalSdkVersion = configureActiveLegacyDas(das, "3.14.0-252.0.dev", legacyReanalyzeLatch)

        val problemsView = DartProblemsView.getInstance(project)
        problemsView.updateErrorsForFile("/test.dart", listOf(createSampleError("/test.dart")))
        val errorHashMap = getErrorHashMap(das)
        synchronized(errorHashMap) { errorHashMap.put("/test.dart", 42) }

        try {
            val failingLspServer = createMockLspServer { null }
            val mockProject = createMockProject(servers = listOf(failingLspServer), legacyDasIfCreated = das)

            val event = TestActionEvent.createTestEvent(SimpleDataContext.getSimpleContext(CommonDataKeys.PROJECT, mockProject))
            ReanalyzeDartSourcesAction().actionPerformed(event)

            assertTrue("Expected DartProblemsView to be cleared synchronously on EDT", problemsView.currentFilePathToErrors.isEmpty())
            synchronized(errorHashMap) {
                assertTrue("Expected cached error hashes to be cleared synchronously on EDT", errorHashMap.isEmpty())
            }
            assertTrue("Expected fallback to legacy analysis_reanalyze()", legacyReanalyzeLatch.await(5, TimeUnit.SECONDS))
        } finally {
            restoreLegacyDasSdkVersion(das, originalSdkVersion)
        }
    }

    fun testOlderSdkUsesLegacyAnalysisReanalyzeWithoutCallingLsp() {
        val das = DartAnalysisServerService.getInstance(project)
        val legacyReanalyzeLatch = CountDownLatch(1)
        val originalSdkVersion = configureActiveLegacyDas(das, "3.13.0", legacyReanalyzeLatch)

        try {
            val lspRequestSent = AtomicBoolean(false)
            val mockLspServer = createMockLspServer {
                lspRequestSent.set(true)
                true
            }
            val mockProject = createMockProject(servers = listOf(mockLspServer), legacyDasIfCreated = das)

            val event = TestActionEvent.createTestEvent(SimpleDataContext.getSimpleContext(CommonDataKeys.PROJECT, mockProject))
            ReanalyzeDartSourcesAction().actionPerformed(event)

            assertTrue("Expected older SDK to invoke legacy analysis_reanalyze()", legacyReanalyzeLatch.await(5, TimeUnit.SECONDS))
            assertFalse("Older SDK must not send LSP dart/reanalyze", lspRequestSent.get())
        } finally {
            restoreLegacyDasSdkVersion(das, originalSdkVersion)
        }
    }

    private fun configureActiveLegacyDas(
        das: DartAnalysisServerService,
        sdkVersion: String,
        reanalyzeLatch: CountDownLatch,
    ): String {
        val sdkVersionField = DartAnalysisServerService::class.java.getDeclaredField("mySdkVersion").apply { isAccessible = true }
        val originalSdkVersion = sdkVersionField.get(das) as String
        sdkVersionField.set(das, sdkVersion)

        val stubSocket = object : AnalysisServerSocket {
            override fun getErrorStream(): ByteLineReaderStream? = null
            override fun getRequestSink(): RequestSink? = null
            override fun getResponseStream(): ResponseStream? = null
            override fun isOpen(): Boolean = true
            override fun start() {}
            override fun stop() {}
        }
        val stubServer = object : RemoteAnalysisServerImpl(stubSocket) {
            override fun isSocketOpen(): Boolean = true
            override fun analysis_reanalyze() {
                reanalyzeLatch.countDown()
            }
            override fun server_openUrlRequest(url: String?) {}
            override fun server_showMessageRequest(
                messageType: String?,
                message: String?,
                messageActions: MutableList<MessageAction>?,
                consumer: ShowMessageRequestConsumer?,
            ) {}
            override fun lsp_workspaceApplyEdit(
                params: DartLspApplyWorkspaceEditParams?,
                consumer: DartLspWorkspaceApplyEditRequestConsumer?,
            ) {}
        }
        das.setServer(stubServer)
        return originalSdkVersion
    }

    private fun restoreLegacyDasSdkVersion(das: DartAnalysisServerService, originalSdkVersion: String) {
        val sdkVersionField = DartAnalysisServerService::class.java.getDeclaredField("mySdkVersion").apply { isAccessible = true }
        sdkVersionField.set(das, originalSdkVersion)
        das.setServer(null)
    }

    @Suppress("UNCHECKED_CAST")
    private fun getErrorHashMap(das: DartAnalysisServerService): Object2IntMap<String> {
        val field = DartAnalysisServerService::class.java.getDeclaredField("myFilePathToErrorsHash").apply { isAccessible = true }
        return field.get(das) as Object2IntMap<String>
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

    private fun createMockDartLanguageServer(onReanalyze: () -> CompletableFuture<Any?>): DartLanguageServer =
        Proxy.newProxyInstance(
            DartLanguageServer::class.java.classLoader,
            arrayOf(DartLanguageServer::class.java)
        ) { _, method, _ ->
            if (method.name == "reanalyze") onReanalyze() else null
        } as DartLanguageServer

    private fun createMockLspServer(onSendRequestSync: ((Lsp4jServer) -> CompletableFuture<Any?>) -> Any?): LspServer =
        Proxy.newProxyInstance(
            LspServer::class.java.classLoader,
            arrayOf(LspServer::class.java)
        ) { proxy, method, args ->
            when (method.name) {
                "getState" -> LspServerState.Running
                "sendRequestSync" -> {
                    @Suppress("UNCHECKED_CAST")
                    val sender = args.last() as (Lsp4jServer) -> CompletableFuture<Any?>
                    onSendRequestSync(sender)
                }
                "hashCode" -> System.identityHashCode(proxy)
                "equals" -> proxy === args?.firstOrNull()
                else -> null
            }
        } as LspServer

    private fun createMockProject(
        servers: List<LspServer>,
        legacyDasIfCreated: DartAnalysisServerService?,
        legacyGetServiceCalled: AtomicBoolean = AtomicBoolean(false),
        onIsDisposed: (() -> Unit)? = null,
    ): Project {
        val delegateProject = project
        val userData = UserDataHolderBase()
        val mockLspServerManager = Proxy.newProxyInstance(
            LspServerManager::class.java.classLoader,
            arrayOf(LspServerManager::class.java)
        ) { _, method, _ ->
            if (method.name == "getServersForProvider") servers else null
        } as LspServerManager

        return Proxy.newProxyInstance(
            Project::class.java.classLoader,
            arrayOf(Project::class.java)
        ) { proxy, method, args ->
            when {
                method.name == "isDisposed" -> {
                    onIsDisposed?.invoke()
                    delegateProject.isDisposed
                }
                args?.firstOrNull() == DartAnalysisServerService::class.java && method.name == "getServiceIfCreated" -> legacyDasIfCreated
                args?.firstOrNull() == DartAnalysisServerService::class.java && method.name == "getService" -> {
                    legacyGetServiceCalled.set(true)
                    legacyDasIfCreated
                }
                args?.firstOrNull() == LspServerManager::class.java && method.name == "getService" -> mockLspServerManager
                method.name == "equals" -> proxy === args?.firstOrNull()
                method.name == "hashCode" -> System.identityHashCode(proxy)
                method.name == "toString" -> "MockProject(${delegateProject.name})"
                else -> {
                    val target = if (method.declaringClass.isAssignableFrom(UserDataHolder::class.java)) userData else delegateProject
                    if (args == null) method.invoke(target) else method.invoke(target, *args)
                }
            }
        } as Project
    }
}
