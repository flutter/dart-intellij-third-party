/*
 * Copyright 2026 The Chromium Authors. All rights reserved.
 * Use of this source code is governed by a BSD-style license that can be
 * found in the LICENSE file.
 */
package com.jetbrains.lang.dart.lsp

import com.intellij.notification.Notification
import com.intellij.notification.NotificationType
import com.intellij.notification.Notifications
import com.intellij.openapi.application.impl.NonBlockingReadActionImpl
import com.intellij.openapi.ui.TestDialog
import com.intellij.openapi.ui.TestDialogManager
import com.intellij.platform.dartlsp.api.LspServerNotificationsHandler
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.TestActionEvent
import com.jetbrains.lang.dart.DartCodeInsightFixtureTestCase
import com.jetbrains.lang.dart.ide.errorTreeView.DartProblemsView
import com.jetbrains.lang.dart.ide.errorTreeView.DartProblemsViewPanel
import org.eclipse.lsp4j.Diagnostic
import org.eclipse.lsp4j.DiagnosticSeverity
import org.eclipse.lsp4j.MessageActionItem
import org.eclipse.lsp4j.MessageType
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.PublishDiagnosticsParams
import org.eclipse.lsp4j.Range
import org.eclipse.lsp4j.ShowMessageRequestParams
import org.eclipse.lsp4j.jsonrpc.services.GenericEndpoint
import java.lang.reflect.Proxy
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class DartLsp4jClientTest : DartCodeInsightFixtureTestCase() {

    override fun tearDown() {
        try {
            TestDialogManager.setTestDialog(TestDialog.DEFAULT)
        } catch (e: Throwable) {
            addSuppressedException(e)
        } finally {
            super.tearDown()
        }
    }

    private fun createMockHandler(onPublish: (PublishDiagnosticsParams) -> Unit = {}): LspServerNotificationsHandler {
        return Proxy.newProxyInstance(
            LspServerNotificationsHandler::class.java.classLoader,
            arrayOf(LspServerNotificationsHandler::class.java)
        ) { _, method, args ->
            when {
                method.name == "publishDiagnostics" && args != null && args.isNotEmpty() ->
                    onPublish(args[0] as PublishDiagnosticsParams)
                method.name == "showMessageRequest" ->
                    fail("super.showMessageRequest should not be delegated")
            }
            null
        } as LspServerNotificationsHandler
    }

    fun testPublishDiagnosticsCallsSuperAndUpdatesProblemsView() {
        val testFile = myFixture.addFileToProject(
            "lib/test_diagnostics.dart",
            """
            void main() {
              int x = "string";
            }
            """.trimIndent()
        )
        val fileUri = "file://${testFile.virtualFile.path}"

        var forwardedParams: PublishDiagnosticsParams? = null
        val handler = createMockHandler { forwardedParams = it }
        val client = DartLsp4jClient(project, handler)

        val diagnostic = Diagnostic(
            Range(Position(1, 10), Position(1, 18)),
            "A value of type 'String' can't be assigned to a variable of type 'int'.",
            DiagnosticSeverity.Error,
            "dart",
            "invalid_assignment"
        )
        val params = PublishDiagnosticsParams(fileUri, listOf(diagnostic))

        client.publishDiagnostics(params)

        // 1. Verify super.publishDiagnostics was called and received params
        assertNotNull("super.publishDiagnostics should have been called", forwardedParams)
        assertEquals(fileUri, forwardedParams?.uri)
        assertEquals(1, forwardedParams?.diagnostics?.size)

        // 2. Verify DartProblemsView received and retained the converted errors
        val problemsView = DartProblemsView.getInstance(project)
        val currentErrors = problemsView.currentFilePathToErrors
        val filePath = testFile.virtualFile.path
        assertTrue("DartProblemsView should contain errors for file", currentErrors.containsKey(filePath))
        val errors = requireNotNull(currentErrors[filePath])
        assertEquals(1, errors.size)
        assertEquals("invalid_assignment", errors[0].code)
        assertEquals("A value of type 'String' can't be assigned to a variable of type 'int'.", errors[0].message)
    }

    fun testPublishEmptyDiagnosticsClearsErrorsInProblemsView() {
        val testFile = myFixture.addFileToProject(
            "lib/clear_test.dart",
            "void main() {}"
        )
        val fileUri = "file://${testFile.virtualFile.path}"
        val filePath = testFile.virtualFile.path

        val handler = createMockHandler { }
        val client = DartLsp4jClient(project, handler)
        val problemsView = DartProblemsView.getInstance(project)

        // Publish error first
        val diagnostic = Diagnostic(
            Range(Position(0, 0), Position(0, 4)),
            "Error",
            DiagnosticSeverity.Error,
            "dart",
            "some_error"
        )
        client.publishDiagnostics(PublishDiagnosticsParams(fileUri, listOf(diagnostic)))
        assertTrue(problemsView.currentFilePathToErrors.containsKey(filePath))

        // Publish empty diagnostics
        client.publishDiagnostics(PublishDiagnosticsParams(fileUri, emptyList()))
        assertFalse(
            "Errors should be cleared for file after empty diagnostics published",
            problemsView.currentFilePathToErrors.containsKey(filePath)
        )
    }

    fun testProblemsViewClearAll() {
        val testFile = myFixture.addFileToProject(
            "lib/clear_all_test.dart",
            "void main() {}"
        )
        val fileUri = "file://${testFile.virtualFile.path}"
        val filePath = testFile.virtualFile.path

        val handler = createMockHandler { }
        val client = DartLsp4jClient(project, handler)
        val problemsView = DartProblemsView.getInstance(project)

        val diagnostic = Diagnostic(
            Range(Position(0, 0), Position(0, 4)),
            "Error",
            DiagnosticSeverity.Error,
            "dart",
            "some_error"
        )
        client.publishDiagnostics(PublishDiagnosticsParams(fileUri, listOf(diagnostic)))
        assertTrue(problemsView.currentFilePathToErrors.containsKey(filePath))

        problemsView.clearAll()
        assertTrue(
            "clearAll should remove all errors across all files",
            problemsView.currentFilePathToErrors.isEmpty()
        )
    }

    fun testIsFileWithErrorsForFileAndDirectory() {
        val testFile = myFixture.addFileToProject(
            "lib/dir/sub/error_test.dart",
            "void main() {}"
        )
        val fileUri = "file://${testFile.virtualFile.path}"
        val vFile = testFile.virtualFile
        val parentDir = vFile.parent

        val handler = createMockHandler { }
        val client = DartLsp4jClient(project, handler)
        val problemsView = DartProblemsView.getInstance(project)

        val diagnostic = Diagnostic(
            Range(Position(0, 0), Position(0, 4)),
            "Error",
            DiagnosticSeverity.Error,
            "dart",
            "compile_error"
        )
        client.publishDiagnostics(PublishDiagnosticsParams(fileUri, listOf(diagnostic)))

        assertTrue("File should be reported as having errors", problemsView.isFileWithErrors(vFile))
        assertTrue("Parent directory should be reported as having errors", problemsView.isFileWithErrors(parentDir))
        assertTrue(
            "Scope containing file should report errors for launch notifications",
            problemsView.hasErrorsInScope(GlobalSearchScope.fileScope(project, vFile))
        )

        // Empty diagnostics clears errors
        client.publishDiagnostics(PublishDiagnosticsParams(fileUri, emptyList()))
        assertFalse("File should no longer have errors", problemsView.isFileWithErrors(vFile))
        assertFalse("Parent directory should no longer have errors", problemsView.isFileWithErrors(parentDir))
        assertFalse(
            "Scope should no longer report errors after diagnostics cleared",
            problemsView.hasErrorsInScope(GlobalSearchScope.fileScope(project, vFile))
        )
    }

    fun testPanelCreatedReplaysPreExistingDiagnostics() {
        val testFile = myFixture.addFileToProject(
            "lib/replay_test.dart",
            """
            void main() {
              int x = "string";
            }
            """.trimIndent()
        )
        val fileUri = "file://${testFile.virtualFile.path}"

        val handler = createMockHandler { }
        val client = DartLsp4jClient(project, handler)
        val problemsView = DartProblemsView.getInstance(project)
        problemsView.clearAll()

        // 1. Diagnostics arrive before DartProblemsViewPanel exists
        val diagnostic = Diagnostic(
            Range(Position(1, 10), Position(1, 18)),
            "A value of type 'String' can't be assigned to a variable of type 'int'.",
            DiagnosticSeverity.Error,
            "dart",
            "invalid_assignment"
        )
        client.publishDiagnostics(PublishDiagnosticsParams(fileUri, listOf(diagnostic)))

        // 2. Panel is created afterwards and notified via panelCreated(panel)
        val panel = DartProblemsViewPanel(project, problemsView.presentationHelper)
        assertEquals("Panel should initially have 0 rows before replay", 0, panel.rowCount)

        problemsView.panelCreated(panel)
        NonBlockingReadActionImpl.waitForAsyncTaskCompletion()
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue()

        assertEquals("Panel should display replayed diagnostic row", 1, panel.rowCount)
    }

    fun testPublishDiagnosticsFiltersOutTodoDiagnostics() {
        val testFile = myFixture.addFileToProject(
            "lib/todo_filter_test.dart",
            "// TODO: something"
        )
        val fileUri = "file://${testFile.virtualFile.path}"
        val filePath = testFile.virtualFile.path

        val handler = createMockHandler { }
        val client = DartLsp4jClient(project, handler)
        val problemsView = DartProblemsView.getInstance(project)

        val todoDiagnostic = Diagnostic(
            Range(Position(0, 0), Position(0, 18)),
            "TODO: something",
            DiagnosticSeverity.Information,
            "dart",
            "todo"
        )
        client.publishDiagnostics(PublishDiagnosticsParams(fileUri, listOf(todoDiagnostic)))

        assertFalse(
            "TODO diagnostics should be filtered out from DartProblemsView",
            problemsView.currentFilePathToErrors.containsKey(filePath)
        )
    }

    fun testPublishDiagnosticsIgnoredWhenProjectDisposed() {
        val testFile = myFixture.addFileToProject(
            "lib/disposed_test.dart",
            "void main() {}"
        )
        val fileUri = "file://${testFile.virtualFile.path}"
        var handlerCalled = false
        val handler = createMockHandler { handlerCalled = true }

        val disposedProject = Proxy.newProxyInstance(
            com.intellij.openapi.project.Project::class.java.classLoader,
            arrayOf(com.intellij.openapi.project.Project::class.java)
        ) { _, method, _ ->
            if (method.name == "isDisposed") true else null
        } as com.intellij.openapi.project.Project

        val client = DartLsp4jClient(disposedProject, handler)
        val diagnostic = Diagnostic(
            Range(Position(0, 0), Position(0, 1)),
            "Error",
            DiagnosticSeverity.Error,
            "dart",
            "error_code"
        )
        client.publishDiagnostics(PublishDiagnosticsParams(fileUri, listOf(diagnostic)))

        assertFalse("super.publishDiagnostics should not be called if project is disposed", handlerCalled)
    }

    fun testDescriptorAdvertisesShowMessageRequestAndAllowOpenUri() {
        val descriptor = DartLspServerDescriptor(project)

        val experimental = descriptor.clientCapabilities.experimental as? Map<*, *>
        assertNotNull("experimental clientCapabilities should be a map", experimental)
        assertEquals(true, experimental?.get("supportsWindowShowMessageRequest"))
        assertNotNull("closingLabels experimental capability should be preserved", experimental?.get("closingLabels"))

        val initOptions = descriptor.createInitializationOptions() as? Map<*, *>
        assertNotNull("initializationOptions should be a map", initOptions)
        assertEquals(true, initOptions?.get("allowOpenUri"))
        assertEquals(true, initOptions?.get("closingLabels"))
    }

    fun testShowMessageRequestInModalContextShowsDialogAndReturnsChosenAction() {
        val shownMessages = mutableListOf<String>()
        TestDialogManager.setTestDialog { message ->
            shownMessages += message
            1
        }

        val actions = listOf(MessageActionItem("Rename Anyway"), MessageActionItem("Cancel"))
        val params = ShowMessageRequestParams(actions).apply {
            type = MessageType.Warning
            message = "Class 'Greeter' already declares method with name 'hello'."
        }

        val client = DartLsp4jClient(project, createMockHandler(), isModalContext = { true })
        val future = client.showMessageRequest(params)
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()

        assertEquals(listOf("Class 'Greeter' already declares method with name 'hello'."), shownMessages)
        assertTrue("Future should be completed", future.isDone)
        assertEquals("Cancel", future.get(1, TimeUnit.SECONDS)?.title)
    }

    fun testShowMessageRequestInModalContextReturnsNullWhenDialogCancelled() {
        TestDialogManager.setTestDialog { -1 }

        val actions = listOf(MessageActionItem("Rename Anyway"), MessageActionItem("Cancel"))
        val params = ShowMessageRequestParams(actions).apply {
            type = MessageType.Error
            message = "Rename conflict"
        }

        val client = DartLsp4jClient(project, createMockHandler(), isModalContext = { true })
        val future = client.showMessageRequest(params)
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()

        assertTrue("Future should be completed when dialog is dismissed", future.isDone)
        assertNull(future.get(1, TimeUnit.SECONDS))
    }

    fun testShowMessageRequestInNonModalContextCompletesOnActionClick() {
        TestDialogManager.setTestDialog { fail("Modal dialog should not be shown in non-modal context"); 0 }
        val notifications = mutableListOf<Notification>()
        project.messageBus.connect(testRootDisposable).subscribe(Notifications.TOPIC, object : Notifications {
            override fun notify(notification: Notification) {
                notifications += notification
            }
        })

        val actions = listOf(MessageActionItem("Learn more"), MessageActionItem("Dismiss"))
        val params = ShowMessageRequestParams(actions).apply {
            type = MessageType.Info
            message = "Your project contains issues that can be fixed by dart fix."
        }

        val client = DartLsp4jClient(project, createMockHandler(), isModalContext = { false })
        val future = client.showMessageRequest(params)
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()

        val notification = notifications.single()
        assertEquals("Dart Analysis Server", notification.groupId)
        assertEquals(NotificationType.INFORMATION, notification.type)
        assertEquals("Your project contains issues that can be fixed by dart fix.", notification.content)
        assertEquals(listOf("Learn more", "Dismiss"), notification.actions.map { it.templatePresentation.text })
        assertFalse("Future should remain pending until user clicks or dismisses", future.isDone)

        val clickEvent = TestActionEvent.createTestEvent()
        notification.actions[0].actionPerformed(clickEvent)

        assertTrue("Notification should expire after clicking an action", notification.isExpired)
        assertTrue("Future should be completed after clicking an action", future.isDone)
        assertEquals("Learn more", future.get(1, TimeUnit.SECONDS)?.title)
    }

    fun testShowMessageRequestInNonModalContextCompletesWithNullOnExpiry() {
        TestDialogManager.setTestDialog { fail("Modal dialog should not be shown in non-modal context"); 0 }
        val notifications = mutableListOf<Notification>()
        project.messageBus.connect(testRootDisposable).subscribe(Notifications.TOPIC, object : Notifications {
            override fun notify(notification: Notification) {
                notifications += notification
            }
        })

        val actions = listOf(MessageActionItem("Yes"), MessageActionItem("No"))
        val params = ShowMessageRequestParams(actions).apply {
            type = MessageType.Warning
            message = "Apply fixes?"
        }

        val client = DartLsp4jClient(project, createMockHandler(), isModalContext = { false })
        val future = client.showMessageRequest(params)
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()

        val notification = notifications.single()
        assertEquals(NotificationType.WARNING, notification.type)
        assertFalse(future.isDone)

        notification.expire()

        assertTrue("Future must complete with null when notification expires (IJPL-265167)", future.isDone)
        assertNull(future.get(1, TimeUnit.SECONDS))
    }

    fun testShowMessageRequestWithEmptyActionsNotifiesAndCompletesWithNull() {
        TestDialogManager.setTestDialog { fail("Modal dialog should not be shown when there are no actions"); 0 }
        val notifications = mutableListOf<Notification>()
        project.messageBus.connect(testRootDisposable).subscribe(Notifications.TOPIC, object : Notifications {
            override fun notify(notification: Notification) {
                notifications += notification
            }
        })

        val params = ShowMessageRequestParams(emptyList()).apply {
            type = MessageType.Error
            message = "Server notice without actions"
        }

        val client = DartLsp4jClient(project, createMockHandler(), isModalContext = { true })
        val future = client.showMessageRequest(params)
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()

        val notification = notifications.single()
        assertEquals(NotificationType.ERROR, notification.type)
        assertEquals("Server notice without actions", notification.content)
        assertEmpty(notification.actions)
        assertTrue("Future must complete with null when actions is empty (IJPL-265167)", future.isDone)
        assertNull(future.get(1, TimeUnit.SECONDS))
    }

    fun testShowMessageRequestCompletesWithNullWhenProjectDisposedBeforeAndDuringDispatch() {
        val disposed = AtomicBoolean(true)
        val mockProject = Proxy.newProxyInstance(
            com.intellij.openapi.project.Project::class.java.classLoader,
            arrayOf(com.intellij.openapi.project.Project::class.java)
        ) { _, method, _ ->
            if (method.name == "isDisposed") disposed.get() else null
        } as com.intellij.openapi.project.Project

        val params = ShowMessageRequestParams(listOf(MessageActionItem("OK"))).apply {
            type = MessageType.Info
            message = "Test"
        }

        // Case 1: already disposed before showMessageRequest is called
        val client = DartLsp4jClient(mockProject, createMockHandler(), isModalContext = { false })
        val immediateFuture = client.showMessageRequest(params)
        assertTrue(immediateFuture.isDone)
        assertNull(immediateFuture.get(1, TimeUnit.SECONDS))

        // Case 2: disposed after invokeLater is queued, before the EDT runnable executes
        disposed.set(false)
        val deferredFuture = client.showMessageRequest(params)
        disposed.set(true)
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
        assertTrue("Deferred future must still complete with null when project disposes", deferredFuture.isDone)
        assertNull(deferredFuture.get(1, TimeUnit.SECONDS))
    }

    fun testOpenUriOpensHttpAndHttpsAndRejectsUnsafeOrInvalidUris() {
        val opened = mutableListOf<String>()
        val client = DartLsp4jClient(project, createMockHandler(), browseUri = { opened += it })

        client.openUri(DartOpenUriParams("https://dart.dev/tools/dart-fix"))
        client.openUri(DartOpenUriParams("  http://localhost:8080/docs?a=1  "))
        client.openUri(DartOpenUriParams("file:///etc/passwd"))
        client.openUri(DartOpenUriParams("javascript:alert(1)"))
        client.openUri(DartOpenUriParams("mailto:test@example.com"))
        client.openUri(DartOpenUriParams("https:///missing-host"))
        client.openUri(DartOpenUriParams("not a valid uri"))
        client.openUri(DartOpenUriParams(""))
        client.openUri(DartOpenUriParams(null))

        assertEquals(
            listOf("https://dart.dev/tools/dart-fix", "http://localhost:8080/docs?a=1"),
            opened
        )
    }

    fun testOpenUriIgnoredWhenProjectDisposed() {
        val disposedProject = Proxy.newProxyInstance(
            com.intellij.openapi.project.Project::class.java.classLoader,
            arrayOf(com.intellij.openapi.project.Project::class.java)
        ) { _, method, _ ->
            if (method.name == "isDisposed") true else null
        } as com.intellij.openapi.project.Project

        val opened = mutableListOf<String>()
        val client = DartLsp4jClient(disposedProject, createMockHandler(), browseUri = { opened += it })

        client.openUri(DartOpenUriParams("https://dart.dev/tools/dart-fix"))

        assertEmpty(opened)
    }

    fun testJsonRpcEndpointDispatchesShowMessageRequestAndOpenUri() {
        TestDialogManager.setTestDialog { 0 }
        val opened = mutableListOf<String>()
        val client = DartLsp4jClient(
            project,
            createMockHandler(),
            isModalContext = { true },
            browseUri = { opened += it },
        )
        val endpoint = GenericEndpoint(client)

        val requestParams = ShowMessageRequestParams(listOf(MessageActionItem("Proceed"))).apply {
            type = MessageType.Info
            message = "Continue?"
        }
        val responseFuture = endpoint.request("window/showMessageRequest", requestParams)
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
        val chosen = responseFuture.get(1, TimeUnit.SECONDS) as? MessageActionItem
        assertEquals("Proceed", chosen?.title)

        endpoint.notify("dart/openUri", DartOpenUriParams("https://dart.dev/"))
        assertEquals(listOf("https://dart.dev/"), opened)
    }
}
