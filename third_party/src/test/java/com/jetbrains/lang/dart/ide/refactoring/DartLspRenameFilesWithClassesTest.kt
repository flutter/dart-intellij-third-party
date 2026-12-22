/*
 * Copyright 2026 The Chromium Authors. All rights reserved.
 * Use of this source code is governed by a BSD-style license that can be
 * found in the LICENSE file.
 */
package com.jetbrains.lang.dart.ide.refactoring

import com.google.dart.server.AnalysisServerSocket
import com.google.dart.server.Consumer
import com.google.dart.server.DartLspWorkspaceApplyEditRequestConsumer
import com.google.dart.server.ShowMessageRequestConsumer
import com.google.dart.server.internal.remote.ByteLineReaderStream
import com.google.dart.server.internal.remote.RemoteAnalysisServerImpl
import com.google.dart.server.internal.remote.RequestSink
import com.google.dart.server.internal.remote.ResponseStream
import com.google.gson.JsonArray
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import com.intellij.codeInsight.template.impl.TemplateManagerImpl
import com.intellij.ide.trustedProjects.TrustedProjects
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.impl.NonBlockingReadActionImpl
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.BaseProjectDirectories
import com.intellij.openapi.ui.TestDialog
import com.intellij.openapi.ui.TestDialogManager
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.dartlsp.api.LspServerManager
import com.intellij.platform.dartlsp.api.LspServerState
import com.intellij.platform.dartlsp.impl.LspServerImpl
import com.intellij.platform.dartlsp.impl.LspServerManagerImpl
import com.intellij.platform.dartlsp.impl.features.rename.LspRenameHandler
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.fixtures.IdeaTestFixtureFactory
import com.intellij.testFramework.fixtures.TempDirTestFixture
import com.jetbrains.lang.dart.DartCodeInsightFixtureTestCase
import com.jetbrains.lang.dart.analyzer.DartAnalysisServerService
import com.jetbrains.lang.dart.lsp.DartBridgeLspServerManager
import com.jetbrains.lang.dart.lsp.DartLspServerDescriptor
import com.jetbrains.lang.dart.lsp.DartLspServerSupportProvider
import com.jetbrains.lang.dart.sdk.DartConfigurable
import com.jetbrains.lang.dart.sdk.DartSdk
import org.dartlang.analysis.server.protocol.DartLspApplyWorkspaceEditParams
import org.dartlang.analysis.server.protocol.MessageAction
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/**
 * Renames `MyWidget` to `MyButton` in the editor, with an analysis server that also renames `my_widget.dart` to `my_button.dart`.
 */
class DartLspRenameFilesWithClassesTest : DartCodeInsightFixtureTestCase() {

    private lateinit var contentRoot: VirtualFile
    private lateinit var sdk: DartSdk
    private lateinit var originalSdkVersion: String

    private lateinit var widgetFile: VirtualFile
    private lateinit var mainFile: VirtualFile

    private val willRenameRequests = CopyOnWriteArrayList<JsonObject>()
    private val nextRequestId = AtomicInteger(1)

    /** The members `result` or `error` of the server's answers. */
    @Volatile
    private var prepareRenameAnswer = JsonObject()

    @Volatile
    private var renameAnswer = JsonObject()

    @Volatile
    private var willRenameAnswer: () -> JsonObject = { result(null) }

    // The handler and LspServerDescriptor.findFileByUri need files with "file" URIs.
    override fun createTempDirTestFixture(): TempDirTestFixture =
        IdeaTestFixtureFactory.getFixtureFactory().createTempDirTestFixture()

    override fun setUp() {
        super.setUp()
        TrustedProjects.setProjectTrusted(project, true)
        contentRoot = myFixture.tempDirFixture.findOrCreateDir("")
        PsiTestUtil.addContentRoot(module, contentRoot)

        sdk = requireNotNull(DartSdk.getDartSdk(project))
        originalSdkVersion = sdk.version
        // The test SDK is older than DartAnalysisServerService.MIN_LSP_RENAME_SDK_VERSION.
        setSdkVersion("3.14.0")
        DartConfigurable.setExperimentalLspFeaturesEnabled(project, true)

        val das = DartAnalysisServerService.getInstance(project)
        das.semanticTokensLegendFuture.complete(null)
        das.setServer(StubRemoteAnalysisServer())

        TemplateManagerImpl.setTemplateTesting(testRootDisposable)
        // IntelliJ asks before it undoes a change of several files.
        TestDialogManager.setTestDialog(TestDialog.OK, testRootDisposable)

        widgetFile = myFixture.addFileToProject("lib/my_widget.dart", "class MyWidget {}\n").virtualFile
        // Both edits of the server are in the same line, and the import comes first.
        mainFile = myFixture.addFileToProject("lib/main.dart", "import 'my_widget.dart' show MyWidget;\n").virtualFile
        renameAnswer = result(
            workspaceEdit(
                textEdit(widgetFile, 6, 14, "MyButton"),
                textEdit(mainFile, 29, 37, "MyButton"),
                renameFile(uri(widgetFile), uri(widgetFile).replace("my_widget", "my_button")),
            )
        )
        willRenameAnswer = { result(workspaceEdit(textEdit(mainFile, 7, 23, "'my_button.dart'"))) }
    }

    override fun tearDown() {
        try {
            NonBlockingReadActionImpl.waitForAsyncTaskCompletion()
            project.getService(DartBridgeLspServerManager::class.java).stopBridgeServer()
            DartAnalysisServerService.getInstance(project).setServer(null)
            DartConfigurable.setExperimentalLspFeaturesEnabled(project, false)
            setSdkVersion(originalSdkVersion)
            PsiTestUtil.removeContentEntry(module, contentRoot)
        }
        catch (e: Throwable) {
            addSuppressedException(e)
        }
        finally {
            super.tearDown()
        }
    }

    fun testFileAndImportsAreRenamedWithTheClass() {
        var textsDuringRequest: List<String>? = null
        val answer = willRenameAnswer
        willRenameAnswer = {
            textsDuringRequest = ApplicationManager.getApplication().runReadAction<List<String>> { listOf(text(widgetFile), text(mainFile)) }
            answer()
        }

        renameClass(widgetFile, 6)

        assertRenamedWithFile()
        val file = willRenameRequests.single().getAsJsonObject("params").getAsJsonArray("files").single().asJsonObject
        assertTrue(file.get("oldUri").asString.endsWith("/lib/my_widget.dart"))
        assertTrue(file.get("newUri").asString.endsWith("/lib/my_button.dart"))
        // The server computes both edits for the same text.
        assertEquals(listOf("class MyWidget {}\n", "import 'my_widget.dart' show MyWidget;\n"), textsDuringRequest)
    }

    fun testFileIsRenamedWhenTheRenameStartsInAnotherFile() {
        renameClass(mainFile, 29)

        assertRenamedWithFile()
    }

    fun testImportInAFileThatDoesNotUseTheClass() {
        val otherFile = myFixture.addFileToProject("lib/other.dart", "import 'my_widget.dart';\n").virtualFile
        willRenameAnswer = {
            result(
                workspaceEdit(
                    textEdit(mainFile, 7, 23, "'my_button.dart'"),
                    textEdit(otherFile, 7, 23, "'my_button.dart'"),
                )
            )
        }

        renameClass(widgetFile, 6)

        assertRenamedWithFile()
        assertEquals("import 'my_button.dart';\n", text(otherFile))
    }

    fun testFileKeepsItsNameWhenTheNewNameIsTaken() {
        val existingFile = myFixture.addFileToProject("lib/my_button.dart", "// other\n").virtualFile

        renameClass(widgetFile, 6)

        assertOnlyClassRenamed()
        assertEmpty(willRenameRequests)
        assertEquals("// other\n", text(existingFile))
    }

    fun testFileIsRenamedWhenNoImportNeedsAnUpdate() {
        // The server's answer in this case. It answers null only if it can't compute the edits.
        willRenameAnswer = { result(workspaceEdit()) }

        renameClass(widgetFile, 6)

        assertEquals("my_button.dart", widgetFile.name)
        assertEquals("class MyButton {}\n", text(widgetFile))
        assertEquals("import 'my_widget.dart' show MyButton;\n", text(mainFile))
    }

    fun testFileKeepsItsNameWithoutImportUpdates() {
        willRenameAnswer = { result(null) }

        renameClass(widgetFile, 6)

        assertOnlyClassRenamed()
    }

    fun testFileKeepsItsNameWhenTheImportRequestFails() {
        willRenameAnswer = {
            JsonObject().apply {
                add("error", JsonObject().apply {
                    addProperty("code", -32603)
                    addProperty("message", "failed")
                })
            }
        }

        renameClass(widgetFile, 6)

        assertOnlyClassRenamed()
    }

    fun testNoImportRequestWithoutAFileRename() {
        renameAnswer = result(workspaceEdit(textEdit(widgetFile, 6, 14, "MyButton"), textEdit(mainFile, 29, 37, "MyButton")))

        renameClass(widgetFile, 6)

        assertOnlyClassRenamed()
        assertEmpty(willRenameRequests)
    }

    fun testUndoInTheRenamedFile() {
        renameClass(widgetFile, 6)
        assertRenamedWithFile()

        assertUndoAndRedo(widgetFile)
    }

    fun testUndoInTheImportingFile() {
        renameClass(widgetFile, 6)
        assertRenamedWithFile()

        assertUndoAndRedo(mainFile)
    }

    private fun assertUndoAndRedo(file: VirtualFile) {
        myFixture.openFileInEditor(file)

        myFixture.performEditorAction(IdeActions.ACTION_UNDO)
        assertEquals("my_widget.dart", widgetFile.name)
        assertEquals("class MyWidget {}\n", text(widgetFile))
        assertEquals("import 'my_widget.dart' show MyWidget;\n", text(mainFile))

        myFixture.performEditorAction(IdeActions.ACTION_REDO)
        assertRenamedWithFile()
    }

    private fun assertRenamedWithFile() {
        assertEquals("my_button.dart", widgetFile.name)
        assertEquals("class MyButton {}\n", text(widgetFile))
        assertEquals("import 'my_button.dart' show MyButton;\n", text(mainFile))
    }

    private fun assertOnlyClassRenamed() {
        assertEquals("my_widget.dart", widgetFile.name)
        assertEquals("class MyButton {}\n", text(widgetFile))
        assertEquals("import 'my_widget.dart' show MyButton;\n", text(mainFile))
    }

    /** Runs the in-place rename on the `MyWidget` at [start] in the first line of [file]. */
    private fun renameClass(file: VirtualFile, start: Int) {
        prepareRenameAnswer = result(JsonObject().apply {
            add("range", range(start, start + "MyWidget".length))
            addProperty("placeholder", "MyWidget")
        })
        myFixture.openFileInEditor(file)
        myFixture.editor.caretModel.moveToOffset(start)
        startServer(file)

        LspRenameHandler().invoke(project, myFixture.editor, myFixture.file, SimpleDataContext.getProjectContext(project))
        myFixture.type("MyButton\n")

        waitFor("The class is renamed") { text(widgetFile) == "class MyButton {}\n" && text(mainFile).endsWith("show MyButton;\n") }
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    }

    private fun startServer(file: VirtualFile) {
        waitFor("The content root is a base directory") {
            val baseDirs = BaseProjectDirectories.getInstance(project)
            !baseDirs.isProcessing && baseDirs.contains(contentRoot)
        }
        project.getService(DartBridgeLspServerManager::class.java).startBridgeServer()
        val servers = { LspServerManager.getInstance(project).getServersForProvider(DartLspServerSupportProvider::class.java) }
        waitFor("The bridge server runs") { servers().any { it.state == LspServerState.Running } }
        servers().forEach { (it as LspServerImpl).documentSyncManager.openForOpenedOrUnsavedFiles() }
        NonBlockingReadActionImpl.waitForAsyncTaskCompletion()
        waitFor("The file is open on the server") {
            LspServerManagerImpl.getInstanceImpl(project).getServersWithThisFileOpen(file).isNotEmpty()
        }
    }

    private fun waitFor(description: String, condition: () -> Boolean) =
        PlatformTestUtil.waitWithEventsDispatching("Timed out: $description", condition, 10)

    private fun setSdkVersion(version: String) {
        DartSdk::class.java.getDeclaredField("myVersion").apply { isAccessible = true }.set(sdk, version)
    }

    private fun text(file: VirtualFile): String = requireNotNull(FileDocumentManager.getInstance().getDocument(file)).text

    private fun uri(file: VirtualFile): String = DartLspServerDescriptor(project).getFileUri(file)

    private fun result(result: JsonObject?) = JsonObject().apply { add("result", result) }

    private fun workspaceEdit(vararg changes: JsonObject) = JsonObject().apply {
        add("documentChanges", JsonArray().apply { changes.forEach(::add) })
    }

    private fun textEdit(file: VirtualFile, start: Int, end: Int, newText: String) = JsonObject().apply {
        add("textDocument", JsonObject().apply {
            addProperty("uri", uri(file))
            add("version", JsonNull.INSTANCE)
        })
        add("edits", JsonArray().apply {
            add(JsonObject().apply {
                add("range", range(start, end))
                addProperty("newText", newText)
            })
        })
    }

    private fun renameFile(oldUri: String, newUri: String) = JsonObject().apply {
        addProperty("kind", "rename")
        addProperty("oldUri", oldUri)
        addProperty("newUri", newUri)
    }

    private fun range(start: Int, end: Int) = JsonObject().apply {
        add("start", position(start))
        add("end", position(end))
    }

    private fun position(character: Int) = JsonObject().apply {
        addProperty("line", 0)
        addProperty("character", character)
    }

    private inner class StubRemoteAnalysisServer : RemoteAnalysisServerImpl(StubSocket) {
        override fun isSocketOpen(): Boolean = true
        override fun generateUniqueId(): String = "req_${nextRequestId.getAndIncrement()}"
        override fun sendRequestToServer(id: String, request: JsonObject) = answer(id, request)
        override fun sendRequestToServer(id: String, request: JsonObject, consumer: Consumer?) = answer(id, request)
        override fun sendResponseToServer(response: JsonObject) {}
        override fun sendNotificationToServer(notification: JsonObject) {}

        private fun answer(id: String, request: JsonObject) {
            ApplicationManager.getApplication().executeOnPooledThread {
                val lspMessage = request.getAsJsonObject("params")?.getAsJsonObject("lspMessage")
                processResponse(JsonObject().apply {
                    addProperty("id", id)
                    add("result", JsonObject().apply {
                        if (lspMessage != null) add("lspResponse", lspResponse(lspMessage))
                    })
                })
            }
        }

        private fun lspResponse(lspMessage: JsonObject): JsonObject {
            val response = when (lspMessage.get("method").asString) {
                "textDocument/prepareRename" -> prepareRenameAnswer
                "textDocument/rename" -> renameAnswer
                "workspace/willRenameFiles" -> {
                    willRenameRequests.add(lspMessage)
                    willRenameAnswer()
                }
                else -> result(null)
            }.deepCopy()
            response.addProperty("jsonrpc", "2.0")
            response.add("id", lspMessage.get("id"))
            return response
        }

        override fun server_openUrlRequest(url: String?) {}
        override fun server_showMessageRequest(
            type: String?,
            message: String?,
            actions: MutableList<MessageAction>?,
            consumer: ShowMessageRequestConsumer?,
        ) {}

        override fun lsp_workspaceApplyEdit(
            params: DartLspApplyWorkspaceEditParams?,
            consumer: DartLspWorkspaceApplyEditRequestConsumer?,
        ) {}
    }

    private object StubSocket : AnalysisServerSocket {
        override fun getErrorStream(): ByteLineReaderStream? = null
        override fun getRequestSink(): RequestSink? = null
        override fun getResponseStream(): ResponseStream? = null
        override fun isOpen(): Boolean = true
        override fun start() {}
        override fun stop() {}
    }
}
