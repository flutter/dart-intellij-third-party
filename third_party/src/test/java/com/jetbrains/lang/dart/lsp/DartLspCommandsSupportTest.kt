/*
 * Copyright 2026 The Chromium Authors. All rights reserved.
 * Use of this source code is governed by a BSD-style license that can be
 * found in the LICENSE file.
 */
package com.jetbrains.lang.dart.lsp

import com.intellij.notification.Notification
import com.intellij.notification.NotificationType
import com.intellij.notification.Notifications
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.WriteAction
import com.intellij.platform.dartlsp.api.Lsp4jServer
import com.intellij.platform.dartlsp.api.LspServer
import com.intellij.platform.dartlsp.api.customization.LspCommandsDisabled
import com.intellij.testFramework.PlatformTestUtil
import com.jetbrains.lang.dart.DartBundle
import com.jetbrains.lang.dart.DartCodeInsightFixtureTestCase
import com.jetbrains.lang.dart.analyzer.DartAnalysisServerService
import com.jetbrains.lang.dart.sdk.DartConfigurable
import com.jetbrains.lang.dart.sdk.DartSdk
import org.eclipse.lsp4j.Command
import org.eclipse.lsp4j.DidChangeConfigurationParams
import org.eclipse.lsp4j.DidChangeWatchedFilesParams
import org.eclipse.lsp4j.ExecuteCommandParams
import org.eclipse.lsp4j.services.WorkspaceService
import java.lang.reflect.Proxy
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

class DartLspCommandsSupportTest : DartCodeInsightFixtureTestCase() {

    private fun createFakeLspServer(
        onResolve: (InteractiveExecuteCommandParams) -> InteractiveExecuteCommandParams?,
        onExecute: (ExecuteCommandParams) -> Unit,
    ): LspServer {
        val fakeWorkspaceService = object : WorkspaceService {
            override fun executeCommand(params: ExecuteCommandParams): CompletableFuture<Any> {
                onExecute(params)
                return CompletableFuture.completedFuture(null)
            }
            override fun didChangeConfiguration(params: DidChangeConfigurationParams) {}
            override fun didChangeWatchedFiles(params: DidChangeWatchedFilesParams) {}
        }

        val fakeDartServer = Proxy.newProxyInstance(
            DartLanguageServer::class.java.classLoader,
            arrayOf(DartLanguageServer::class.java),
        ) { _, method, args ->
            when (method.name) {
                "resolveCommand" -> CompletableFuture.completedFuture(onResolve(args[0] as InteractiveExecuteCommandParams))
                "getWorkspaceService" -> fakeWorkspaceService
                else -> null
            }
        } as DartLanguageServer

        return Proxy.newProxyInstance(
            LspServer::class.java.classLoader,
            arrayOf(LspServer::class.java),
        ) { _, method, args ->
            when (method.name) {
                "sendRequestSync" -> {
                    @Suppress("UNCHECKED_CAST")
                    val fn = args.first { it is Function1<*, *> } as (Lsp4jServer) -> CompletableFuture<*>
                    fn(fakeDartServer).get(5, TimeUnit.SECONDS)
                }
                "sendNotification" -> {
                    @Suppress("UNCHECKED_CAST")
                    val fn = args[0] as (Lsp4jServer) -> Unit
                    fn(fakeDartServer)
                    Unit
                }
                else -> null
            }
        } as LspServer
    }

    fun testBuildLspCapabilitiesIncludesInteractiveFormsAndRegexAndResourceOperations() {
        val enabledCaps = DartAnalysisServerService.buildLspCapabilities("3.14.0", true, true, true)
        val workspaceEdit = enabledCaps.getAsJsonObject("workspace").getAsJsonObject("workspaceEdit")
        assertTrue(workspaceEdit.get("documentChanges").asBoolean)
        val resourceOperations = workspaceEdit.getAsJsonArray("resourceOperations").map { it.asString }
        assertEquals(listOf("create"), resourceOperations)

        val general = enabledCaps.getAsJsonObject("general")
        assertNotNull("general capabilities must be present", general)
        assertEquals("ECMAScript", general.getAsJsonObject("regularExpressions").get("engine").asString)

        val experimental = enabledCaps.getAsJsonObject("experimental")
        assertNotNull("experimental capabilities must be present", experimental)
        assertTrue("closingLabels should be preserved in experimental", experimental.has("closingLabels"))
        val interactiveResolve = experimental.getAsJsonObject("interactiveResolve")
        assertNotNull("interactiveResolve must be present when supportsLspCodeActions is true", interactiveResolve)
        val inputTypes = interactiveResolve.getAsJsonArray("inputTypes").map { it.asString }
        assertEquals(listOf("string", "file", "bool", "number"), inputTypes)

        val disabledCaps = DartAnalysisServerService.buildLspCapabilities("3.14.0", true, true, false)
        val disabledWorkspaceEdit = disabledCaps.getAsJsonObject("workspace").getAsJsonObject("workspaceEdit")
        assertTrue(disabledWorkspaceEdit.get("documentChanges").asBoolean)
        assertFalse(
            "resourceOperations must not be advertised when supportsLspCodeActions is false",
            disabledWorkspaceEdit.has("resourceOperations"),
        )
        val disabledExperimental = disabledCaps.getAsJsonObject("experimental")
        assertNotNull(disabledExperimental)
        assertFalse("interactiveResolve must not be present when supportsLspCodeActions is false", disabledExperimental.has("interactiveResolve"))
    }

    fun testDescriptorClientCapabilitiesAndCommandsCustomizerForInteractiveForms() {
        val wasExperimentalEnabled = DartConfigurable.isExperimentalLspFeaturesEnabled(project)
        val sdk = requireNotNull(DartSdk.getDartSdk(project))
        val versionField = DartSdk::class.java.getDeclaredField("myVersion").apply { isAccessible = true }
        val originalVersion = sdk.version
        val descriptor = DartLspServerDescriptor(project)
        try {
            DartConfigurable.setExperimentalLspFeaturesEnabled(project, true)
            versionField.set(sdk, "3.14.0")
            assertTrue(DartConfigurable.isLspCodeActionsEnabled(project))

            val capsEnabled = descriptor.clientCapabilities
            assertEquals("ECMAScript", capsEnabled.general?.regularExpressions?.engine)
            @Suppress("UNCHECKED_CAST")
            val expEnabled = capsEnabled.experimental as? Map<String, Any?>
            assertNotNull(expEnabled)
            @Suppress("UNCHECKED_CAST")
            val interactiveResolve = expEnabled?.get("interactiveResolve") as? Map<String, Any?>
            assertNotNull("interactiveResolve must be advertised on SDK 3.14.0+", interactiveResolve)
            assertEquals(listOf("string", "file", "bool", "number"), interactiveResolve?.get("inputTypes"))
            assertTrue(descriptor.lspCustomization.commandsCustomizer is DartLspCommandsSupport)

            // Older SDK (3.13.0 < 3.14.0-137.0.dev) -> disabled
            versionField.set(sdk, "3.13.0")
            assertFalse(DartConfigurable.isLspCodeActionsEnabled(project))
            @Suppress("UNCHECKED_CAST")
            val expOlderSdk = descriptor.clientCapabilities.experimental as? Map<String, Any?>
            assertNull(expOlderSdk?.get("interactiveResolve"))
            assertSame(LspCommandsDisabled, descriptor.lspCustomization.commandsCustomizer)

            // Experimental setting disabled on SDK 3.14.0 -> disabled
            versionField.set(sdk, "3.14.0")
            DartConfigurable.setExperimentalLspFeaturesEnabled(project, false)
            val capsDisabled = descriptor.clientCapabilities
            assertEquals("ECMAScript", capsDisabled.general?.regularExpressions?.engine)
            @Suppress("UNCHECKED_CAST")
            val expDisabled = capsDisabled.experimental as? Map<String, Any?>
            assertNotNull(expDisabled)
            assertNull(expDisabled?.get("interactiveResolve"))
            assertSame(LspCommandsDisabled, descriptor.lspCustomization.commandsCustomizer)
        } finally {
            DartConfigurable.setExperimentalLspFeaturesEnabled(project, wasExperimentalEnabled)
            versionField.set(sdk, originalVersion)
        }
    }

    fun testImmediateExecutionWhenNoFormFields() {
        var resolvedRequestParams: InteractiveExecuteCommandParams? = null
        var executedCommandParams: ExecuteCommandParams? = null

        val fakeLspServer = createFakeLspServer(
            onResolve = { req ->
                resolvedRequestParams = req
                InteractiveExecuteCommandParams(
                    command = req.command,
                    arguments = listOf(mapOf("kind" to "inline_method", "resolved" to true)),
                    formFields = null,
                )
            },
            onExecute = { executedCommandParams = it },
        )

        val dummyFile = myFixture.configureByText("test.dart", "void main() {}").virtualFile
        val support = DartLspCommandsSupport(project)
        support.executeCommand(fakeLspServer, dummyFile, Command("Inline Method", "refactor.perform", listOf("initial")))

        assertNotNull("command/resolve must be called first", resolvedRequestParams)
        assertEquals("refactor.perform", resolvedRequestParams?.command)
        assertEquals(listOf("initial"), resolvedRequestParams?.arguments)

        assertNotNull("workspace/executeCommand must be called with resolved arguments when formFields is null", executedCommandParams)
        assertEquals("refactor.perform", executedCommandParams?.command)
        assertEquals(listOf(mapOf("kind" to "inline_method", "resolved" to true)), executedCommandParams?.arguments)
    }

    fun testExecuteCommandDefersInsideWriteAction() {
        var resolvedInsideWriteAction: Boolean? = null
        var executedCommandParams: ExecuteCommandParams? = null
        val fakeLspServer = createFakeLspServer(
            onResolve = { req ->
                resolvedInsideWriteAction = ApplicationManager.getApplication().isWriteAccessAllowed
                req.copy(formFields = null)
            },
            onExecute = { executedCommandParams = it },
        )

        val dummyFile = myFixture.configureByText("defer_test.dart", "void main() {}").virtualFile
        val support = DartLspCommandsSupport(project)

        WriteAction.run<RuntimeException> {
            support.executeCommand(fakeLspServer, dummyFile, Command("Add import", "dart.edit.sendWorkspaceEdit", listOf("arg")))
            assertNull("command/resolve must be deferred while WriteAction is held", resolvedInsideWriteAction)
            assertNull("workspace/executeCommand must not run synchronously inside WriteAction", executedCommandParams)
        }
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
        assertEquals(false, resolvedInsideWriteAction)
        assertEquals("dart.edit.sendWorkspaceEdit", executedCommandParams?.command)
    }

    fun testExecuteCommandNotifiesErrorOnNullResolve() {
        var executedCommandParams: ExecuteCommandParams? = null
        val fakeLspServer = createFakeLspServer(
            onResolve = { null },
            onExecute = { executedCommandParams = it },
        )

        val notifications = mutableListOf<Notification>()
        project.messageBus.connect(testRootDisposable).subscribe(
            Notifications.TOPIC,
            object : Notifications {
                override fun notify(notification: Notification) {
                    notifications.add(notification)
                }
            },
        )

        val dummyFile = myFixture.configureByText("null_resolve_test.dart", "void main() {}").virtualFile
        val support = DartLspCommandsSupport(project)
        support.executeCommand(fakeLspServer, dummyFile, Command("Extract Method", "refactor.perform", listOf("arg")))

        assertNull("workspace/executeCommand must not run when command/resolve returns null", executedCommandParams)
        val errorNotification = notifications.find { it.content == DartBundle.message("dart.refactoring.lsp.no.response") }
        assertNotNull("Expected user-facing error notification on null command/resolve response", errorNotification)
        assertEquals(NotificationType.ERROR, errorNotification?.type)
        assertEquals("Extract Method", errorNotification?.title)

        // Null command.title (e.g. Gson-deserialized Command() omitting title) must fall back to DartBundle "dart.title" without NPE.
        notifications.clear()
        val untitledCommand = Command().apply {
            command = "refactor.perform"
            arguments = listOf("arg")
        }
        support.executeCommand(fakeLspServer, dummyFile, untitledCommand)
        val fallbackNotification = notifications.find { it.content == DartBundle.message("dart.refactoring.lsp.no.response") }
        assertNotNull("Expected error notification when command.title is null", fallbackNotification)
        assertEquals(DartBundle.message("dart.title"), fallbackNotification?.title)
    }
}
