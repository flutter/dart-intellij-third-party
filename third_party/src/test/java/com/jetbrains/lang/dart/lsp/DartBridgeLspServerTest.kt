/*
 * Copyright 2026 The Chromium Authors. All rights reserved.
 * Use of this source code is governed by a BSD-style license that can be
 * found in the LICENSE file.
 */
package com.jetbrains.lang.dart.lsp

import com.google.dart.server.AnalysisServerSocket
import com.google.dart.server.GetTypeHierarchyConsumer
import com.google.dart.server.Consumer
import com.google.dart.server.DartLspWorkspaceApplyEditRequestConsumer
import com.google.dart.server.JsonConsumer
import com.google.dart.server.ResponseListener
import com.google.dart.server.ShowMessageRequestConsumer
import com.google.dart.server.internal.remote.ByteLineReaderStream
import com.google.dart.server.internal.remote.RemoteAnalysisServerImpl
import com.google.dart.server.internal.remote.RequestSink
import com.google.dart.server.internal.remote.ResponseStream
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.reflect.TypeToken
import com.intellij.icons.AllIcons
import com.intellij.ide.hierarchy.LanguageCallHierarchy
import com.intellij.ide.util.PropertiesComponent
import com.intellij.lang.parameterInfo.LanguageParameterInfo
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.ActionUiKind
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.colors.TextAttributesKey
import com.intellij.openapi.project.Project
import com.intellij.platform.dartlsp.api.Lsp4jServer
import com.intellij.platform.dartlsp.api.LspServer
import com.intellij.platform.dartlsp.api.LspServerManager
import com.intellij.platform.dartlsp.api.LspServerState
import com.intellij.platform.dartlsp.api.customization.LspCallHierarchySupport
import com.intellij.platform.dartlsp.api.customization.LspSignatureHelpSupport
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.searches.DefinitionsScopedSearch
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.PlatformTestUtil
import com.jetbrains.lang.dart.DartLanguage
import com.jetbrains.lang.dart.ide.errorTreeView.DartProblemsView
import org.dartlang.analysis.server.protocol.AnalysisError
import org.dartlang.analysis.server.protocol.AnalysisErrorSeverity
import org.dartlang.analysis.server.protocol.AnalysisErrorType
import org.dartlang.analysis.server.protocol.Location as DasLocation
import com.jetbrains.lang.dart.psi.DartClass
import com.jetbrains.lang.dart.sdk.DartConfigurable
import com.jetbrains.lang.dart.DartCodeInsightFixtureTestCase
import com.jetbrains.lang.dart.analyzer.DartAnalysisServerService
import com.jetbrains.lang.dart.ide.annotator.DartAnnotator
import com.jetbrains.lang.dart.ide.toolingDaemon.DartToolingDaemonService
import com.jetbrains.lang.dart.ide.actions.DartStyleAction
import com.jetbrains.lang.dart.sdk.DartSdk
import java.lang.reflect.Proxy
import java.util.concurrent.CountDownLatch
import org.dartlang.analysis.server.protocol.AnalysisService
import org.dartlang.analysis.server.protocol.DartLspApplyWorkspaceEditParams
import org.dartlang.analysis.server.protocol.HighlightRegionType
import org.dartlang.analysis.server.protocol.MessageAction
import org.dartlang.analysis.server.protocol.RequestError
import org.eclipse.lsp4j.ApplyWorkspaceEditParams
import org.eclipse.lsp4j.ApplyWorkspaceEditResponse
import org.eclipse.lsp4j.CallHierarchyIncomingCallsParams
import org.eclipse.lsp4j.CallHierarchyItem
import org.eclipse.lsp4j.CallHierarchyOutgoingCallsParams
import org.eclipse.lsp4j.CallHierarchyPrepareParams
import org.eclipse.lsp4j.CodeAction
import org.eclipse.lsp4j.CodeActionContext
import org.eclipse.lsp4j.CodeActionParams
import org.eclipse.lsp4j.Command
import org.eclipse.lsp4j.CompletionItem
import org.eclipse.lsp4j.CompletionItemKind
import org.eclipse.lsp4j.CompletionParams
import org.eclipse.lsp4j.ConfigurationItem
import org.eclipse.lsp4j.ConfigurationParams
import org.eclipse.lsp4j.DidChangeConfigurationParams
import org.eclipse.lsp4j.DocumentFormattingParams
import org.eclipse.lsp4j.DocumentRangeFormattingParams
import org.eclipse.lsp4j.FormattingOptions
import org.eclipse.lsp4j.DocumentHighlightKind
import org.eclipse.lsp4j.DocumentHighlightParams
import org.eclipse.lsp4j.DocumentSymbolParams
import org.eclipse.lsp4j.ExecuteCommandParams
import org.eclipse.lsp4j.FileOperationPatternKind
import org.eclipse.lsp4j.FileRename
import org.eclipse.lsp4j.HoverParams
import org.eclipse.lsp4j.ImplementationParams
import org.eclipse.lsp4j.InitializeParams
import org.eclipse.lsp4j.InitializeResult
import org.eclipse.lsp4j.InlayHintKind
import org.eclipse.lsp4j.InlayHintParams
import org.eclipse.lsp4j.InsertTextFormat
import org.eclipse.lsp4j.MessageActionItem
import org.eclipse.lsp4j.MessageParams
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.PrepareRenameParams
import org.eclipse.lsp4j.PublishDiagnosticsParams
import org.eclipse.lsp4j.Range
import org.eclipse.lsp4j.ReferenceContext
import org.eclipse.lsp4j.ReferenceParams
import org.eclipse.lsp4j.RenameFilesParams
import org.eclipse.lsp4j.RenameParams
import org.eclipse.lsp4j.SemanticTokenModifiers
import org.eclipse.lsp4j.SemanticTokenTypes
import org.eclipse.lsp4j.SemanticTokensLegend
import org.eclipse.lsp4j.SemanticTokensParams
import org.eclipse.lsp4j.ShowMessageRequestParams
import org.eclipse.lsp4j.SignatureHelpParams
import org.eclipse.lsp4j.SymbolKind
import org.eclipse.lsp4j.TextDocumentIdentifier
import org.eclipse.lsp4j.TypeDefinitionParams
import org.eclipse.lsp4j.TypeHierarchyItem
import org.eclipse.lsp4j.TypeHierarchyPrepareParams
import org.eclipse.lsp4j.TypeHierarchySubtypesParams
import org.eclipse.lsp4j.TypeHierarchySupertypesParams
import org.eclipse.lsp4j.WorkspaceEdit
import org.eclipse.lsp4j.jsonrpc.Launcher
import org.eclipse.lsp4j.jsonrpc.MessageConsumer
import org.eclipse.lsp4j.jsonrpc.RemoteEndpoint
import org.eclipse.lsp4j.jsonrpc.ResponseErrorException
import org.eclipse.lsp4j.jsonrpc.messages.Either
import org.eclipse.lsp4j.jsonrpc.messages.RequestMessage
import org.eclipse.lsp4j.jsonrpc.messages.ResponseErrorCode
import org.eclipse.lsp4j.jsonrpc.messages.ResponseMessage
import org.eclipse.lsp4j.services.LanguageClient
import com.jetbrains.lang.dart.highlight.DartSyntaxHighlighterColors
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CancellationException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.logging.Filter
import java.util.logging.Level
import java.util.logging.LogRecord
import java.util.logging.Logger as JulLogger

class DartBridgeLspServerTest : DartCodeInsightFixtureTestCase() {

    private lateinit var bridgeServer: DartBridgeLspServer
    private lateinit var capturedListener: ResponseListener
    private lateinit var mockServer: RemoteAnalysisServerImpl
    private val mockClient = MockLanguageClient()
    private val capturedRequests = CopyOnWriteArrayList<JsonObject>()
    private val capturedResponses = CopyOnWriteArrayList<JsonObject>()
    private val capturedNotifications = CopyOnWriteArrayList<JsonObject>()
    private var capturedConsumer: Consumer? = null
    @Volatile private var requestObserver: ((JsonObject) -> Unit)? = null
    private var legacyHierarchyRequests = 0
    private val legacyHierarchyArguments = CopyOnWriteArrayList<Triple<String, Int, Boolean>>()
    private var nextRequestId = 123

    override fun setUp() {
        super.setUp()

        val das = DartAnalysisServerService.getInstance(project)

        val sdk = requireNotNull(com.jetbrains.lang.dart.sdk.DartSdk.getDartSdk(project)) { "Dart SDK not found" }

        // Align mySdkHome and mySdkVersion in DartAnalysisServerService via reflection to bypass re-start check
        val serviceClass = DartAnalysisServerService::class.java
        
        val sdkHomeField = serviceClass.getDeclaredField("mySdkHome").apply { isAccessible = true }
        sdkHomeField.set(das, sdk.homePath)
        
        val dasSdkVersionField = serviceClass.getDeclaredField("mySdkVersion").apply { isAccessible = true }
        dasSdkVersionField.set(das, sdk.version)

        val stubSocket = createStubSocket()
        mockServer = object : RemoteAnalysisServerImpl(stubSocket) {
            override fun addResponseListener(listener: ResponseListener) {
                capturedListener = listener
                super.addResponseListener(listener)
            }
            
            override fun search_getTypeHierarchy(file: String, offset: Int, superOnly: Boolean, consumer: GetTypeHierarchyConsumer) {
                legacyHierarchyRequests++
                legacyHierarchyArguments.add(Triple(file, offset, superOnly))
                consumer.computedHierarchy(emptyList())
            }

            override fun generateUniqueId(): String = (nextRequestId++).toString()

            override fun isSocketOpen(): Boolean = true

            override fun sendRequestToServer(id: String, request: JsonObject) {
                capturedRequests.add(request)
                requestObserver?.invoke(request)
            }

            override fun sendRequestToServer(id: String, request: JsonObject, consumer: Consumer) {
                capturedRequests.add(request)
                capturedConsumer = consumer
                requestObserver?.invoke(request)
            }

            override fun sendResponseToServer(response: JsonObject) {
                capturedResponses.add(response)
            }

            override fun sendNotificationToServer(notification: JsonObject) {
                capturedNotifications.add(notification)
            }

            override fun server_openUrlRequest(url: String?) {}

            override fun server_showMessageRequest(
                messageType: String?,
                message: String?,
                messageActions: MutableList<MessageAction>?,
                consumer: ShowMessageRequestConsumer?
            ) {}

            override fun lsp_workspaceApplyEdit(
                params: DartLspApplyWorkspaceEditParams?,
                consumer: DartLspWorkspaceApplyEditRequestConsumer?
            ) {}
        }

        das.setServer(mockServer)

        bridgeServer = DartBridgeLspServer(project)
        bridgeServer.connect(mockClient)
    }

    override fun tearDown() {
        try {
            if (::bridgeServer.isInitialized) {
                bridgeServer.stop()
            }
            val das = DartAnalysisServerService.getInstance(project)
            das.setServer(null)
            
            val serviceClass = DartAnalysisServerService::class.java
            val sdkHomeField = serviceClass.getDeclaredField("mySdkHome").apply { isAccessible = true }
            sdkHomeField.set(das, null)
            val dasSdkVersionField = serviceClass.getDeclaredField("mySdkVersion").apply { isAccessible = true }
            dasSdkVersionField.set(das, null)
            
            capturedRequests.clear()
            capturedNotifications.clear()
            capturedResponses.clear()
            capturedConsumer = null
            requestObserver = null
        } catch (e: Throwable) {
            addSuppressedException(e)
        } finally {
            super.tearDown()
        }
    }

    private fun createStubSocket(): AnalysisServerSocket {
        return object : AnalysisServerSocket {
            override fun getErrorStream(): ByteLineReaderStream? = null
            override fun getRequestSink(): RequestSink? = null
            override fun getResponseStream(): ResponseStream? = null
            override fun isOpen(): Boolean = true
            override fun start() {}
            override fun stop() {}
        }
    }

    private fun withPinnedSdkVersion(version: String, block: () -> Unit) {
        val sdk = requireNotNull(DartSdk.getDartSdk(project)) { "Dart SDK not found" }
        val das = DartAnalysisServerService.getInstance(project)
        val sdkVersionField = DartSdk::class.java.getDeclaredField("myVersion").apply { isAccessible = true }
        val dasSdkVersionField = DartAnalysisServerService::class.java.getDeclaredField("mySdkVersion").apply {
            isAccessible = true
        }
        val originalSdkVersion = sdk.version
        val originalDasVersion = dasSdkVersionField.get(das)
        try {
            sdkVersionField.set(sdk, version)
            dasSdkVersionField.set(das, version)
            block()
        } finally {
            sdkVersionField.set(sdk, originalSdkVersion)
            dasSdkVersionField.set(das, originalDasVersion)
        }
    }

    fun testStyleActionRedirectsWithoutContactingLegacyDasWhenExperimentalLspIsEnabled() {
        myFixture.configureByText("action.dart", "void main() {}")
        val action = DartStyleAction()
        val context = SimpleDataContext.builder()
            .add(CommonDataKeys.PROJECT, project)
            .add(CommonDataKeys.EDITOR, myFixture.editor)
            .build()
        val event = AnActionEvent.createEvent(
            action,
            context,
            null,
            ActionPlaces.MAIN_MENU,
            ActionUiKind.NONE,
            null,
        )
        val properties = PropertiesComponent.getInstance(project)
        try {
            properties.setValue("dart.lsp.experimental.enabled", false, true)
            action.update(event)
            assertTrue(event.presentation.isVisible)
            assertTrue(event.presentation.isEnabled)
            properties.setValue("dart.lsp.experimental.enabled", true, true)
            action.update(event)
            assertTrue("Dart.DartStyle must remain visible in MainMenu", event.presentation.isVisible)
            assertTrue("Dart.DartStyle must remain enabled when redirecting to ReformatCode", event.presentation.isEnabled)
            action.actionPerformed(event)
            assertTrue("The redirected action must not send legacy edit.format to DAS", capturedRequests.isEmpty())
        } finally {
            properties.unsetValue("dart.lsp.experimental.enabled")
        }
    }

    fun testFormattingCapabilities() {
        val capabilities = bridgeServer.initialize(InitializeParams()).get(5, TimeUnit.SECONDS).capabilities
        assertEquals(true, capabilities.documentFormattingProvider?.left)
        assertEquals(true, capabilities.documentRangeFormattingProvider?.left)
    }

    fun testFormattingTransportReturnsEditsWithoutChangingTheDocument() {
        val file = myFixture.configureByText("format.dart", "void main(){}").virtualFile
        val uri = DartLspServerDescriptor(project).getFileUri(file)
        val future = bridgeServer.formatting(formattingParams(uri))
        val params = formattingRequestParams("textDocument/formatting")
        assertEquals(uri, params.getAsJsonObject("textDocument").get("uri").asString)
        assertEquals(2, params.getAsJsonObject("options").size())
        assertEquals(2, params.getAsJsonObject("options").get("tabSize").asInt)
        assertTrue(params.getAsJsonObject("options").get("insertSpaces").asBoolean)

        respondToFormatting("""[{"range":{"start":{"line":0,"character":11},"end":{"line":0,"character":11}},"newText":" "}]""")
        val edits = future.get(5, TimeUnit.SECONDS)
        assertEquals(1, edits.size)
        assertEquals(Range(Position(0, 11), Position(0, 11)), edits.single().range)
        assertEquals(" ", edits.single().newText)
        // This is the bridge boundary, not an IDE edit-application test.
        assertEquals("void main(){}", myFixture.editor.document.text)
    }

    fun testRangeFormattingTransportPreservesSelectionAndOptions() {
        val selection = Range(Position(1, 2), Position(3, 4))
        val future = bridgeServer.rangeFormatting(DocumentRangeFormattingParams().apply {
            textDocument = TextDocumentIdentifier("file:///range.dart")
            options = FormattingOptions(4, false)
            range = selection
        })
        val params = formattingRequestParams("textDocument/rangeFormatting")
        assertEquals("file:///range.dart", params.getAsJsonObject("textDocument").get("uri").asString)
        assertEquals(JsonParser.parseString("""{"start":{"line":1,"character":2},"end":{"line":3,"character":4}}"""), params.get("range"))
        val options = params.getAsJsonObject("options")
        assertEquals(2, options.size())
        assertEquals(4, options.get("tabSize").asInt)
        assertFalse(options.get("insertSpaces").asBoolean)
        respondToFormatting("[]")
        assertTrue(future.get(5, TimeUnit.SECONDS).isEmpty())
    }

    fun testFormattingNullResponseMeansNoEdits() {
        val future = bridgeServer.formatting(formattingParams())
        respondToFormatting("null")
        assertNull(future.get(5, TimeUnit.SECONDS))
    }

    fun testRangeFormattingReportsServerError() {
        val future = bridgeServer.rangeFormatting(DocumentRangeFormattingParams().apply {
            textDocument = TextDocumentIdentifier("file:///range.dart")
            options = FormattingOptions(2, true)
            range = Range(Position(0, 0), Position(1, 0))
        })
        capturedListener.onResponse("""{"id":"123","result":{"lspResponse":{"id":"123","error":{"code":-32603,"message":"format failed"}}}}""")
        try {
            future.get(5, TimeUnit.SECONDS)
            fail("Server errors must reach the formatting caller")
        } catch (error: java.util.concurrent.ExecutionException) {
            val cause = error.cause as ResponseErrorException
            assertEquals(-32603, cause.responseError.code)
            assertEquals("format failed", cause.responseError.message)
        }
    }

    fun testRetiredFormattingIgnoresLatePayloadWithoutDroppingAnActiveRequest() {
        for (cancel in listOf(true, false)) {
            val retired = bridgeServer.formatting(formattingParams())
            val retiredId = capturedRequests.last().get("id").asString
            val active = bridgeServer.formatting(formattingParams())
            val activeId = capturedRequests.last().get("id").asString
            assertFalse(retiredId == activeId)
            val timeout = java.util.concurrent.TimeoutException("format timed out")
            if (cancel) assertTrue(retired.cancel(true))
            else assertTrue(retired.completeExceptionally(timeout))

            // A retired response must be ignored before decoding its invalid error payload.
            // Without completion cleanup this reaches the parser and raises a logged error.
            capturedListener.onResponse(
                """{"id":"$retiredId","result":{"lspResponse":{"error":{"code":{},"message":"stale response"}}}}"""
            )
            capturedListener.onResponse(
                """{"id":"$activeId","result":{"lspResponse":{"result":[]}}}"""
            )
            assertTrue("Retiring one request must not discard another", active.get(5, TimeUnit.SECONDS).isEmpty())
            if (cancel) assertTrue(retired.isCancelled)
            else {
                try {
                    retired.get(5, TimeUnit.SECONDS)
                    fail("A stale response must not replace the caller's timeout")
                } catch (error: java.util.concurrent.ExecutionException) {
                    assertSame(timeout, error.cause)
                }
            }
        }
    }

    fun testShutdownRetainsOwnershipOfFormattingAndOtherPendingRequests() {
        val hover = bridgeServer.hover(HoverParams(TextDocumentIdentifier("file:///test.dart"), Position(0, 0)))
        val formatting = bridgeServer.formatting(formattingParams())
        val requests = capturedRequests.filter { it.get("method")?.asString == "lsp.handle" }
        assertEquals(2, requests.size)
        assertFalse(requests[0].get("id") == requests[1].get("id"))

        bridgeServer.shutdown().get(5, TimeUnit.SECONDS)

        assertTrue(hover.isCancelled)
        assertTrue(formatting.isCancelled)
    }

    private fun formattingParams(uri: String = "file:///test.dart") = DocumentFormattingParams().apply {
        textDocument = TextDocumentIdentifier(uri)
        options = FormattingOptions(2, true)
    }

    private fun formattingRequestParams(method: String): JsonObject {
        val request = capturedRequests.single { it.get("method")?.asString == "lsp.handle" }
        val message = request.getAsJsonObject("params").getAsJsonObject("lspMessage")
        assertEquals(request.get("id"), message.get("id"))
        assertEquals(method, message.get("method").asString)
        return message.getAsJsonObject("params")
    }

    private fun respondToFormatting(result: String) {
        capturedListener.onResponse("""{"id":"123","result":{"lspResponse":{"jsonrpc":"2.0","id":"123","result":$result}}}""")
    }

    fun testForwardRequest() {
        val params = HoverParams().apply {
            textDocument = TextDocumentIdentifier("file://test.dart")
            position = Position(1, 2)
        }

        bridgeServer.hover(params)

        val jsonObject = requireNotNull(capturedRequests.find { it.get("method")?.asString == "lsp.handle" }) {
            "An lsp.handle request should be sent to DAS"
        }
        
        assertEquals("123", jsonObject.get("id")?.asString)

        val outerParams = jsonObject.getAsJsonObject("params")
        val lspMessage = outerParams.getAsJsonObject("lspMessage")
        assertEquals("123", lspMessage.get("id").asString)
        assertEquals("textDocument/hover", lspMessage.get("method").asString)
    }

    fun testHandleDasResponse() {
        val params = HoverParams().apply {
            textDocument = TextDocumentIdentifier("file://test.dart")
            position = Position(1, 2)
        }

        val future = bridgeServer.hover(params)

        // Simulate successful DAS response containing wrapped LSP response
        val responseJson = """
            {
              "id": "123",
              "result": {
                "lspResponse": {
                  "jsonrpc": "2.0",
                  "id": "123",
                  "result": {
                    "contents": {
                      "kind": "markdown",
                      "value": "Hover Content"
                    }
                  }
                }
              }
            }
        """.trimIndent()

        capturedListener.onResponse(responseJson)

        val result = future.get(5, TimeUnit.SECONDS)
        assertNotNull(result)
        assertTrue("Response contents should contain Hover Content", result.contents.toString().contains("Hover Content"))
    }

    fun testCodeActionRequest() {
        val params = CodeActionParams().apply {
            textDocument = TextDocumentIdentifier("file://test.dart")
            range = Range(Position(0, 0), Position(0, 5))
            context = CodeActionContext(emptyList())
        }

        val future = bridgeServer.codeAction(params)

        val jsonObject = capturedRequests.find { it.get("method")?.asString == "lsp.handle" }
        assertNotNull("An lsp.handle request should be sent to DAS", jsonObject)
        assertEquals("123", jsonObject!!.get("id").asString)

        val lspMessage = jsonObject.getAsJsonObject("params").getAsJsonObject("lspMessage")
        assertEquals("123", lspMessage.get("id").asString)
        assertEquals("textDocument/codeAction", lspMessage.get("method").asString)

        val responseJson = """
            {
              "id": "123",
              "result": {
                "lspResponse": {
                  "jsonrpc": "2.0",
                  "id": "123",
                  "result": [
                    {
                      "title": "Sort Members",
                      "kind": "source.sortMembers",
                      "command": {
                        "command": "dart.edit.sortMembers",
                        "title": "Sort Members"
                      }
                    },
                    {
                      "title": "Import library 'dart:io'",
                      "kind": "quickfix.import.librarySdk",
                      "command": {
                        "command": "dart.edit.codeAction.apply",
                        "title": "Import library 'dart:io'"
                      }
                    }
                  ]
                }
              }
            }
        """.trimIndent()

        capturedListener.onResponse(responseJson)

        val result = future.get(5, TimeUnit.SECONDS)
        assertEquals(2, result.size)

        // First action should be wrapped as Right(CodeAction)
        assertTrue("First item should be Right (CodeAction)", result[0].isRight)
        assertEquals("Sort Members", result[0].right.title)
        assertEquals("source.sortMembers", result[0].right.kind)
        assertEquals("dart.edit.sortMembers", result[0].right.command.command)

        // Second action should be wrapped as Right(CodeAction)
        assertTrue("Second item should be Right (CodeAction)", result[1].isRight)
        assertEquals("Import library 'dart:io'", result[1].right.title)
        assertEquals("quickfix.import.librarySdk", result[1].right.kind)
        assertNotNull(result[1].right.command)
        assertEquals("dart.edit.codeAction.apply", result[1].right.command.command)
    }

    fun testExecuteCommandRequest() {
        val params = ExecuteCommandParams("dart.edit.sortMembers", listOf(JsonObject().apply {
            addProperty("path", "/path/to/main.dart")
        }))

        val future = bridgeServer.executeCommand(params)

        val jsonObject = requireNotNull(capturedRequests.find { it.get("method")?.asString == "lsp.handle" }) {
            "An lsp.handle request should be sent to DAS"
        }
        assertEquals("123", jsonObject.get("id").asString)

        val lspMessage = jsonObject.getAsJsonObject("params").getAsJsonObject("lspMessage")
        assertEquals("123", lspMessage.get("id").asString)
        assertEquals("workspace/executeCommand", lspMessage.get("method").asString)
        assertEquals("dart.edit.sortMembers", lspMessage.getAsJsonObject("params").get("command").asString)

        val responseJson = """
            {
              "id": "123",
              "result": {
                "lspResponse": {
                  "jsonrpc": "2.0",
                  "id": "123",
                  "result": null
                }
              }
            }
        """.trimIndent()

        capturedListener.onResponse(responseJson)
        assertNull(future.get(5, TimeUnit.SECONDS))
    }

    fun testDiagnosticServerRequest() {
        val future = bridgeServer.diagnosticServer()

        val jsonObject = capturedRequests.find { it.get("method")?.asString == "lsp.handle" }
        assertNotNull("An lsp.handle request should be sent to DAS", jsonObject)
        assertEquals("123", jsonObject!!.get("id").asString)

        val outerParams = jsonObject.getAsJsonObject("params")
        val lspMessage = outerParams.getAsJsonObject("lspMessage")
        assertEquals("123", lspMessage.get("id").asString)
        assertEquals("dart/diagnosticServer", lspMessage.get("method").asString)
        assertFalse("lspMessage should not have params when null is passed", lspMessage.has("params"))

        val responseJson = """
            {
              "id": "123",
              "result": {
                "lspResponse": {
                  "jsonrpc": "2.0",
                  "id": "123",
                  "result": {
                    "port": 9123
                  }
                }
              }
            }
        """.trimIndent()

        capturedListener.onResponse(responseJson)

        val result = future.get(5, TimeUnit.SECONDS)
        assertNotNull(result)
        assertEquals(9123, result.port)
    }

    fun testConnectToDtdRequest() {
        val dtdUri = "ws://127.0.0.1:9124/secret"
        val future = bridgeServer.connectToDtd(ConnectToDtdParams(dtdUri))

        val jsonObject = capturedRequests.find { it.get("method")?.asString == "lsp.handle" }
        assertNotNull("An lsp.handle request should be sent to DAS", jsonObject)
        assertEquals("123", jsonObject!!.get("id").asString)

        val outerParams = jsonObject.getAsJsonObject("params")
        val lspMessage = outerParams.getAsJsonObject("lspMessage")
        assertEquals("123", lspMessage.get("id").asString)
        assertEquals("dart/connectToDtd", lspMessage.get("method").asString)
        val params = lspMessage.getAsJsonObject("params")
        assertNotNull("lspMessage should include params with uri", params)
        assertEquals(dtdUri, params.get("uri").asString)

        val responseJson = """
            {
              "id": "123",
              "result": {
                "lspResponse": {
                  "jsonrpc": "2.0",
                  "id": "123",
                  "result": null
                }
              }
            }
        """.trimIndent()

        capturedListener.onResponse(responseJson)

        assertNull(future.get(5, TimeUnit.SECONDS))
    }

	fun testReanalyzeRequest() {
        val future = bridgeServer.reanalyze()

        val jsonObject = requireNotNull(capturedRequests.find { it.get("method")?.asString == "lsp.handle" }) {
            "An lsp.handle request should be sent to DAS"
        }
        assertEquals("123", jsonObject.get("id").asString)

        val outerParams = jsonObject.getAsJsonObject("params")
        val lspMessage = outerParams.getAsJsonObject("lspMessage")
        assertEquals("123", lspMessage.get("id").asString)
        assertEquals("dart/reanalyze", lspMessage.get("method").asString)
        assertFalse("lspMessage should not have params when null is passed", lspMessage.has("params"))

        val responseJson = """
            {
              "id": "123",
              "result": {
                "lspResponse": {
                  "jsonrpc": "2.0",
                  "id": "123",
                  "result": null
                }
              }
            }
        """.trimIndent()

        capturedListener.onResponse(responseJson)

        assertNull(future.get(5, TimeUnit.SECONDS))
    }

    fun testLspServiceReanalyzeReturnsTrueOnNullResult() {
        val reanalyzeCalled = AtomicBoolean(false)
        val mockLangServer = Proxy.newProxyInstance(
            DartLanguageServer::class.java.classLoader,
            arrayOf(DartLanguageServer::class.java)
        ) { _, method, _ ->
            if (method.name == "reanalyze") {
                reanalyzeCalled.set(true)
                CompletableFuture.completedFuture<Any?>(null)
            } else {
                null
            }
        } as DartLanguageServer

        val mockLspServer = Proxy.newProxyInstance(
            LspServer::class.java.classLoader,
            arrayOf(LspServer::class.java)
        ) { proxy, method, args ->
            when (method.name) {
                "getState" -> LspServerState.Running
                "sendRequestSync" -> {
                    @Suppress("UNCHECKED_CAST")
                    val sender = args.last() as (Lsp4jServer) -> CompletableFuture<Any?>
                    sender(mockLangServer).get(5, TimeUnit.SECONDS)
                }
                "hashCode" -> System.identityHashCode(proxy)
                "equals" -> proxy === args?.firstOrNull()
                else -> null
            }
        } as LspServer

        val mockProject = createMockProjectWithLspServers(listOf(mockLspServer))
        assertEquals(true, DartLspService.reanalyze(mockProject).get(5, TimeUnit.SECONDS))
        assertTrue("Expected dart/reanalyze to be invoked on the LSP server", reanalyzeCalled.get())
    }

    fun testLspServiceReanalyzeReturnsFalseOnErrorNoServerOrDisposedProject() {
        val failingLspServer = Proxy.newProxyInstance(
            LspServer::class.java.classLoader,
            arrayOf(LspServer::class.java)
        ) { proxy, method, args ->
            when (method.name) {
                "getState" -> LspServerState.Running
                "sendRequestSync" -> null
                "hashCode" -> System.identityHashCode(proxy)
                "equals" -> proxy === args?.firstOrNull()
                else -> null
            }
        } as LspServer

        assertEquals(
            false,
            DartLspService.reanalyze(createMockProjectWithLspServers(listOf(failingLspServer))).get(5, TimeUnit.SECONDS)
        )
        assertEquals(
            false,
            DartLspService.reanalyze(createMockProjectWithLspServers(emptyList())).get(5, TimeUnit.SECONDS)
        )
        assertEquals(
            false,
            DartLspService.reanalyze(createMockProjectWithLspServers(listOf(failingLspServer), isDisposed = true)).get(5, TimeUnit.SECONDS)
        )
    }

    private fun createMockProjectWithLspServers(servers: List<LspServer>, isDisposed: Boolean = false): Project {
        val mockLspServerManager = Proxy.newProxyInstance(
            LspServerManager::class.java.classLoader,
            arrayOf(LspServerManager::class.java)
        ) { _, method, _ ->
            if (method.name == "getServersForProvider") servers else null
        } as LspServerManager

        return Proxy.newProxyInstance(
            Project::class.java.classLoader,
            arrayOf(Project::class.java)
        ) { _, method, args ->
            when {
                method.name == "isDisposed" -> isDisposed
                args?.firstOrNull() == LspServerManager::class.java && method.name == "getService" -> mockLspServerManager
                args == null -> method.invoke(project)
                else -> method.invoke(project, *args)
            }
        } as Project
    }

    fun testDescriptorLspServerListenerDoesNotEagerlyCreateDtdService() {
        var getServiceIfCreatedCalled = false
        var getServiceCalled = false
        val mockProject = Proxy.newProxyInstance(
            Project::class.java.classLoader,
            arrayOf(Project::class.java)
        ) { _, method, args ->
            if (args?.firstOrNull() == DartToolingDaemonService::class.java) {
                when (method.name) {
                    "getServiceIfCreated" -> {
                        getServiceIfCreatedCalled = true
                        return@newProxyInstance null
                    }
                    "getService" -> {
                        getServiceCalled = true
                        return@newProxyInstance null
                    }
                }
            }
            if (args == null) method.invoke(project) else method.invoke(project, *args)
        } as Project

        val descriptor = DartLspServerDescriptor(mockProject)
        val listener = descriptor.lspServerListener
        assertNotNull("DartLspServerDescriptor should provide an LspServerListener", listener)

        listener.serverInitialized(InitializeResult())

        assertTrue(
            "serverInitialized should query DartToolingDaemonService via getServiceIfCreated",
            getServiceIfCreatedCalled
        )
        assertFalse(
            "serverInitialized should not eagerly instantiate DartToolingDaemonService via getService",
            getServiceCalled
        )
    }

    fun testConnectToDtdIgnoresAlreadyConnectedStateError() {
        val dtdUri = "ws://127.0.0.1:9124/secret"
        val future = bridgeServer.connectToDtd(ConnectToDtdParams(dtdUri))
        val request = capturedRequests.last { it.lspMethod() == "dart/connectToDtd" }
        val requestId = request.get("id").asString
        val lspId = request.getAsJsonObject("params").getAsJsonObject("lspMessage").get("id").asString

        val responseJson = """
            {
              "id": "$requestId",
              "result": {
                "lspResponse": {
                  "jsonrpc": "2.0",
                  "id": "$lspId",
                  "error": {
                    "code": -32015,
                    "message": "Server is already connected to DTD"
                  }
                }
              }
            }
        """.trimIndent()

        capturedListener.onResponse(responseJson)

        assertNull(future.get(5, TimeUnit.SECONDS))

        // Other LSP error codes (e.g. -32603 InternalError) must still complete exceptionally.
        val otherErrorFuture = bridgeServer.connectToDtd(ConnectToDtdParams(dtdUri))
        val otherRequest = capturedRequests.last { it.lspMethod() == "dart/connectToDtd" }
        val otherRequestId = otherRequest.get("id").asString
        val otherLspId = otherRequest.getAsJsonObject("params").getAsJsonObject("lspMessage").get("id").asString
        val otherErrorJson = """
            {
              "id": "$otherRequestId",
              "result": {
                "lspResponse": {
                  "jsonrpc": "2.0",
                  "id": "$otherLspId",
                  "error": {
                    "code": -32603,
                    "message": "Failed to connect to DTD"
                  }
                }
              }
            }
        """.trimIndent()

        capturedListener.onResponse(otherErrorJson)

        try {
            otherErrorFuture.get(5, TimeUnit.SECONDS)
            fail("Expected non--32015 error to complete connectToDtd exceptionally")
        } catch (expected: ExecutionException) {
            assertTrue(expected.cause?.message?.contains("Failed to connect to DTD") == true)
        }
    }

    fun testDescriptorLspServerListenerConnectsWhenDtdIsRunning() {
        val dtdUri = "ws://127.0.0.1:9125/secret"
        val dtdService = DartToolingDaemonService.getInstance(project)
        val uriField = DartToolingDaemonService::class.java.getDeclaredField("uri").apply { isAccessible = true }
        val sdk = DartSdk.getDartSdk(project)!!
        val versionField = DartSdk::class.java.getDeclaredField("myVersion").apply { isAccessible = true }
        val originalVersion = sdk.version

        val requestSentLatch = CountDownLatch(1)
        val skipSendRequest = AtomicBoolean(false)
        val mockLspServer = Proxy.newProxyInstance(
            LspServer::class.java.classLoader,
            arrayOf(LspServer::class.java)
        ) { proxy, method, args ->
            when (method.name) {
                "getState" -> LspServerState.Running
                "sendRequestSync" -> {
                    if (!skipSendRequest.get()) {
                        @Suppress("UNCHECKED_CAST")
                        val sender = args.last() as (Lsp4jServer) -> CompletableFuture<Any?>
                        sender(bridgeServer)
                        requestSentLatch.countDown()
                    }
                    null
                }
                "hashCode" -> System.identityHashCode(proxy)
                "equals" -> proxy === args?.firstOrNull()
                else -> null
            }
        } as LspServer

        val mockLspServerManager = Proxy.newProxyInstance(
            LspServerManager::class.java.classLoader,
            arrayOf(LspServerManager::class.java)
        ) { _, method, _ ->
            if (method.name == "getServersForProvider") listOf(mockLspServer) else null
        } as LspServerManager

        val mockProject = Proxy.newProxyInstance(
            Project::class.java.classLoader,
            arrayOf(Project::class.java)
        ) { _, method, args ->
            when {
                args?.firstOrNull() == DartToolingDaemonService::class.java && method.name == "getServiceIfCreated" -> dtdService
                args?.firstOrNull() == LspServerManager::class.java && method.name == "getService" -> mockLspServerManager
                args == null -> method.invoke(project)
                else -> method.invoke(project, *args)
            }
        } as Project

        try {
            versionField.set(sdk, "3.8.0")
            uriField.set(dtdService, dtdUri)

            // If sendRequestSync returns null without invoking the sender lambda, the cached URI must be evicted.
            skipSendRequest.set(true)
            DartLspService.connectToDtd(mockProject, dtdUri).get(5, TimeUnit.SECONDS)
            skipSendRequest.set(false)

            val descriptor = DartLspServerDescriptor(mockProject)
            descriptor.lspServerListener.serverInitialized(InitializeResult())

            assertTrue("Expected dart/connectToDtd request to be sent", requestSentLatch.await(5, TimeUnit.SECONDS))
            val connectRequests = capturedRequests.filter {
                it.get("method")?.asString == "lsp.handle" &&
                    it.getAsJsonObject("params")?.getAsJsonObject("lspMessage")?.get("method")?.asString == "dart/connectToDtd"
            }
            assertEquals(1, connectRequests.size)
            assertEquals(
                dtdUri,
                connectRequests[0].getAsJsonObject("params").getAsJsonObject("lspMessage").getAsJsonObject("params").get("uri").asString
            )

            // Calling connectToDtd again for the same running LspServer and URI must not send a duplicate request.
            DartLspService.connectToDtd(mockProject, dtdUri).get(5, TimeUnit.SECONDS)
            val connectRequestsAfterDuplicate = capturedRequests.filter {
                it.get("method")?.asString == "lsp.handle" &&
                    it.getAsJsonObject("params")?.getAsJsonObject("lspMessage")?.get("method")?.asString == "dart/connectToDtd"
            }
            assertEquals(1, connectRequestsAfterDuplicate.size)

            // If the in-flight request fails with a non--32015 error, the cached URI must be evicted so a retry succeeds.
            val requestId = connectRequests[0].get("id").asString
            capturedListener.onResponse(
                """
                {
                  "id": "$requestId",
                  "result": {
                    "lspResponse": {
                      "jsonrpc": "2.0",
                      "id": "$requestId",
                      "error": {
                        "code": -32603,
                        "message": "Transient DTD error"
                      }
                    }
                  }
                }
                """.trimIndent()
            )
            DartLspService.connectToDtd(mockProject, dtdUri).get(5, TimeUnit.SECONDS)
            val connectRequestsAfterRetry = capturedRequests.filter {
                it.get("method")?.asString == "lsp.handle" &&
                    it.getAsJsonObject("params")?.getAsJsonObject("lspMessage")?.get("method")?.asString == "dart/connectToDtd"
            }
            assertEquals(2, connectRequestsAfterRetry.size)
        } finally {
            uriField.set(dtdService, null)
            versionField.set(sdk, originalVersion)
        }
    }

	fun testReanalyzeRequestWithErrorResponse() {
        val future = bridgeServer.reanalyze()

        val responseJson = """
            {
              "id": "123",
              "result": {
                "lspResponse": {
                  "jsonrpc": "2.0",
                  "id": "123",
                  "error": {
                    "code": -32601,
                    "message": "Method not found"
                  }
                }
              }
            }
        """.trimIndent()

        capturedListener.onResponse(responseJson)

        try {
            future.get(5, TimeUnit.SECONDS)
            fail("Expected ExecutionException when server returns an error for dart/reanalyze")
        } catch (e: ExecutionException) {
            assertTrue(e.cause is ResponseErrorException)
        }
    }

    fun testForwardNotification() {
        // Simulate a diagnostics notification from DAS
        val notificationJson = """
            {
              "params": {
                "lspMessage": {
                  "jsonrpc": "2.0",
                  "method": "textDocument/publishDiagnostics",
                  "params": {
                    "uri": "file://test.dart",
                    "diagnostics": []
                  }
                }
              }
            }
        """.trimIndent()

        capturedListener.onResponse(notificationJson)

        assertNotNull(mockClient.publishedDiagnostics)
        assertEquals("file://test.dart", mockClient.publishedDiagnostics?.uri)
        assertTrue(mockClient.publishedDiagnostics?.diagnostics?.isEmpty() == true)
    }

    fun testForwardNotificationSendsALegacyNotification() {
        bridgeServer.forwardNotification("workspace/didChangeConfiguration", DidChangeConfigurationParams(JsonObject()))

        // The server never answers a notification, so wrapping it in an `lsp.handle` request would
        // leave that request unanswered; it travels as a legacy `lsp.notification` instead.
        assertEquals("a notification must not be sent as a request", 0, capturedRequests.size)
        assertEquals(1, capturedNotifications.size)

        val notification = capturedNotifications[0]
        assertEquals("lsp.notification", notification.get("event").asString)
        assertFalse("a legacy notification must not carry an id", notification.has("id"))

        val params = requireNotNull(notification.getAsJsonObject("params")) { "notification should carry params: $notification" }
        val lspNotification = requireNotNull(params.getAsJsonObject("lspNotification")) {
            "params should carry the LSP notification: $params"
        }
        assertEquals("2.0", lspNotification.get("jsonrpc").asString)
        assertEquals("workspace/didChangeConfiguration", lspNotification.get("method").asString)
        assertFalse("an LSP notification must not carry an id", lspNotification.has("id"))

        val settings = requireNotNull(lspNotification.getAsJsonObject("params")?.getAsJsonObject("settings")) {
            "the notification should carry empty settings: $lspNotification"
        }
        assertEquals("the server re-reads the settings itself", JsonObject(), settings)
    }

    fun testGetFileUriFormatting() {
        val descriptor = DartLspServerDescriptor(project)
        val file = myFixture.configureByText("foo.dart", "void main() {}").virtualFile
        val uri = descriptor.getFileUri(file)
        assertTrue(uri.startsWith("file:///"))
        val pathAfterPrefix = uri.substring("file:///".length)
        if (pathAfterPrefix.length >= 2 && (pathAfterPrefix[1] == ':' || pathAfterPrefix.substring(1).startsWith("%3A"))) {
            assertTrue("Drive letter must be uppercase in: $uri", pathAfterPrefix[0].isUpperCase())
        }
    }

    fun testDocumentHighlightRequest() {
        val params = DocumentHighlightParams().apply {
            textDocument = TextDocumentIdentifier("file://test.dart")
            position = Position(1, 2)
        }

        val future = bridgeServer.documentHighlight(params)

        val jsonObject = capturedRequests.find { it.get("method")?.asString == "lsp.handle" }
        assertNotNull("An lsp.handle request should be sent to DAS", jsonObject)
        assertEquals("123", jsonObject!!.get("id").asString)

        val lspMessage = jsonObject.getAsJsonObject("params").getAsJsonObject("lspMessage")
        assertEquals("123", lspMessage.get("id").asString)
        assertEquals("textDocument/documentHighlight", lspMessage.get("method").asString)

        val responseJson = """
            {
              "id": "123",
              "result": {
                "lspResponse": {
                  "jsonrpc": "2.0",
                  "id": "123",
                  "result": [
                    {"range": {"start": {"line": 0, "character": 4}, "end": {"line": 0, "character": 5}}, "kind": 3},
                    {"range": {"start": {"line": 2, "character": 2}, "end": {"line": 2, "character": 3}}, "kind": 2}
                  ]
                }
              }
            }
        """.trimIndent()

        capturedListener.onResponse(responseJson)

        val result = future.get(5, TimeUnit.SECONDS)
        assertEquals(2, result.size)
        assertEquals(DocumentHighlightKind.Write, result[0].kind)
        assertEquals(DocumentHighlightKind.Read, result[1].kind)
    }

    fun testCompletionRequest() {
        val params = CompletionParams().apply {
            textDocument = TextDocumentIdentifier("file://test.dart")
            position = Position(1, 2)
        }

        val future = bridgeServer.completion(params)

        val jsonObject = requireNotNull(capturedRequests.find { it.get("method")?.asString == "lsp.handle" }) {
            "An lsp.handle request should be sent to DAS"
        }
        assertEquals("123", jsonObject.get("id")?.asString)

        val lspMessage = jsonObject.getAsJsonObject("params").getAsJsonObject("lspMessage")
        assertEquals("123", lspMessage.get("id").asString)
        assertEquals("textDocument/completion", lspMessage.get("method").asString)

        val responseJson = """
            {
              "id": "123",
              "result": {
                "lspResponse": {
                  "jsonrpc": "2.0",
                  "id": "123",
                  "result": {
                    "isIncomplete": false,
                    "items": [
                      {
                        "label": "print",
                        "kind": 3,
                        "detail": "void print(Object? object)",
                        "insertText": "print(${'$'}{1:object})",
                        "insertTextFormat": 2
                      }
                    ]
                  }
                }
              }
            }
        """.trimIndent()

        capturedListener.onResponse(responseJson)

        val result = future.get(5, TimeUnit.SECONDS)
        assertNotNull(result)
        assertTrue(result.isRight)
        val completionList = result.right
        assertEquals(1, completionList.items.size)
        assertEquals("print", completionList.items[0].label)
        assertEquals(CompletionItemKind.Function, completionList.items[0].kind)
        assertEquals("print(\${1:object})", completionList.items[0].insertText)
        assertEquals(InsertTextFormat.Snippet, completionList.items[0].insertTextFormat)
    }

    fun testCompletionResolveRequest() {
        val unresolved = CompletionItem().apply {
            label = "unresolvedItem"
        }

        val future = bridgeServer.resolveCompletionItem(unresolved)

        val jsonObject = requireNotNull(capturedRequests.find { it.get("method")?.asString == "lsp.handle" }) {
            "An lsp.handle request should be sent to DAS"
        }
        assertEquals("123", jsonObject.get("id")?.asString)

        val lspMessage = jsonObject.getAsJsonObject("params").getAsJsonObject("lspMessage")
        assertEquals("123", lspMessage.get("id").asString)
        assertEquals("completionItem/resolve", lspMessage.get("method").asString)

        val responseJson = """
            {
              "id": "123",
              "result": {
                "lspResponse": {
                  "jsonrpc": "2.0",
                  "id": "123",
                  "result": {
                    "label": "unresolvedItem",
                    "detail": "Resolved Detail",
                    "documentation": {
                      "kind": "markdown",
                      "value": "Resolved Docs"
                    }
                  }
                }
              }
            }
        """.trimIndent()

        capturedListener.onResponse(responseJson)

        val result = future.get(5, TimeUnit.SECONDS)
        assertNotNull(result)
        assertEquals("unresolvedItem", result.label)
        assertEquals("Resolved Detail", result.detail)
        assertEquals("Resolved Docs", result.documentation.right.value)
    }

    fun testCompletionResolveRequestWithNullResult() {
        val unresolved = CompletionItem().apply {
            label = "unresolvedItem"
            detail = "Original Detail"
        }

        val future = bridgeServer.resolveCompletionItem(unresolved)

        val responseJson = """
            {
              "id": "123",
              "result": {
                "lspResponse": {
                  "jsonrpc": "2.0",
                  "id": "123",
                  "result": null
                }
              }
            }
        """.trimIndent()

        capturedListener.onResponse(responseJson)

        val result = future.get(5, TimeUnit.SECONDS)
        assertNotNull(result)
        assertEquals("unresolvedItem", result.label)
        assertEquals("Original Detail", result.detail)
    }

    fun testCompletionResolveRequestWithErrorResponse() {
        val unresolved = CompletionItem().apply {
            label = "unresolvedItem"
            detail = "Original Detail"
        }

        val future = bridgeServer.resolveCompletionItem(unresolved)

        val responseJson = """
            {
              "id": "123",
              "result": {
                "lspResponse": {
                  "jsonrpc": "2.0",
                  "id": "123",
                  "error": {
                    "code": -32603,
                    "message": "Internal error"
                  }
                }
              }
            }
        """.trimIndent()

        capturedListener.onResponse(responseJson)

        val result = future.get(5, TimeUnit.SECONDS)
        assertNotNull(result)
        assertEquals("unresolvedItem", result.label)
        assertEquals("Original Detail", result.detail)
    }

    fun testCompletionRequestWithErrorResponse() {
        val params = CompletionParams().apply {
            textDocument = TextDocumentIdentifier("file://test.dart")
            position = Position(1, 2)
        }

        val future = bridgeServer.completion(params)

        val responseJson = """
            {
              "id": "123",
              "result": {
                "lspResponse": {
                  "jsonrpc": "2.0",
                  "id": "123",
                  "error": {
                    "code": -32601,
                    "message": "Method not found"
                  }
                }
              }
            }
        """.trimIndent()

        capturedListener.onResponse(responseJson)

        val result = future.get(5, TimeUnit.SECONDS)
        assertNotNull(result)
        assertTrue(result.isRight)
        assertTrue(result.right.items.isEmpty())
    }

    fun testCompletionRequestWithNullResult() {
        val params = CompletionParams().apply {
            textDocument = TextDocumentIdentifier("file://test.dart")
            position = Position(1, 2)
        }

        val future = bridgeServer.completion(params)

        val responseJson = """
            {
              "id": "123",
              "result": {
                "lspResponse": {
                  "jsonrpc": "2.0",
                  "id": "123",
                  "result": null
                }
              }
            }
        """.trimIndent()

        capturedListener.onResponse(responseJson)

        val result = future.get(5, TimeUnit.SECONDS)
        assertNotNull(result)
        assertTrue(result.isRight)
        assertTrue(result.right.items.isEmpty())
    }

    fun testCompletionSupportIconMapping() {
        val support = DartLspCompletionSupport
        val constructorItem = CompletionItem().apply { kind = CompletionItemKind.Constructor }
        assertEquals(AllIcons.Nodes.ClassInitializer, support.getIcon(constructorItem))

        val functionItem = CompletionItem().apply { kind = CompletionItemKind.Function }
        assertEquals(AllIcons.Nodes.Lambda, support.getIcon(functionItem))

        val methodItem = CompletionItem().apply { kind = CompletionItemKind.Method }
        assertEquals(AllIcons.Nodes.Method, support.getIcon(methodItem))
    }

    fun testClientCapabilities() {
        val lspCaps = JsonObject().apply {
            addProperty("testCap", true)
        }
        mockServer.server_setClientCapabilities(listOf("openUrlRequest"), true, lspCaps)

        val req = requireNotNull(capturedRequests.find { it.get("method")?.asString == "server.setClientCapabilities" }) {
            "A server.setClientCapabilities request should be generated"
        }
        val params = req.getAsJsonObject("params")
        assertEquals(true, params.get("supportsUris").asBoolean)
        val lspCapabilities = params.getAsJsonObject("lspCapabilities")
        assertEquals(true, lspCapabilities.get("testCap").asBoolean)
    }

    fun testInlayHintRequest() {
        val params = InlayHintParams().apply {
            textDocument = TextDocumentIdentifier("file://test.dart")
            range = Range(Position(0, 0), Position(10, 0))
        }

        val future = bridgeServer.inlayHint(params)

        val jsonObject = requireNotNull(capturedRequests.find { it.get("method")?.asString == "lsp.handle" }) {
            "An lsp.handle request should be sent to DAS"
        }
        assertEquals("123", jsonObject.get("id")?.asString)

        val lspMessage = jsonObject.getAsJsonObject("params").getAsJsonObject("lspMessage")
        assertEquals("123", lspMessage.get("id").asString)
        assertEquals("textDocument/inlayHint", lspMessage.get("method").asString)

        val sentParams = lspMessage.getAsJsonObject("params")
        assertEquals("file://test.dart", sentParams.getAsJsonObject("textDocument").get("uri").asString)
        assertEquals(0, sentParams.getAsJsonObject("range").getAsJsonObject("start").get("line").asInt)
        assertEquals(10, sentParams.getAsJsonObject("range").getAsJsonObject("end").get("line").asInt)

        val responseJson = """
            {
              "id": "123",
              "result": {
                "lspResponse": {
                  "jsonrpc": "2.0",
                  "id": "123",
                  "result": [
                    {"position": {"line": 0, "character": 5}, "label": "String", "kind": 1},
                    {"position": {"line": 2, "character": 8}, "label": [{"value": "name:"}], "kind": 2}
                  ]
                }
              }
            }
        """.trimIndent()

        capturedListener.onResponse(responseJson)

        val result = future.get(5, TimeUnit.SECONDS)
        assertEquals(2, result.size)
        assertEquals(InlayHintKind.Type, result[0].kind)
        assertEquals("String", result[0].label.left)
        assertEquals(InlayHintKind.Parameter, result[1].kind)
        assertEquals("name:", result[1].label.right[0].value)
    }

    fun testInlayHintRequestWithErrorResponse() {
        val params = InlayHintParams().apply {
            textDocument = TextDocumentIdentifier("file://test.dart")
            range = Range(Position(0, 0), Position(10, 0))
        }

        val future = bridgeServer.inlayHint(params)

        val jsonObject = requireNotNull(capturedRequests.find { it.get("method")?.asString == "lsp.handle" }) {
            "An lsp.handle request should be sent to DAS"
        }
        assertEquals("123", jsonObject.get("id")?.asString)

        val responseJson = """
            {
              "id": "123",
              "result": {
                "lspResponse": {
                  "jsonrpc": "2.0",
                  "id": "123",
                  "error": {
                    "code": -32001,
                    "message": "File not analyzed"
                  }
                }
              }
            }
        """.trimIndent()

        capturedListener.onResponse(responseJson)

        val result = future.get(5, TimeUnit.SECONDS)
        assertTrue(result.isEmpty())
    }

    fun testInlayHintRequestWithNullResult() {
        val params = InlayHintParams().apply {
            textDocument = TextDocumentIdentifier("file://test.dart")
            range = Range(Position(0, 0), Position(10, 0))
        }

        val future = bridgeServer.inlayHint(params)

        val jsonObject = requireNotNull(capturedRequests.find { it.get("method")?.asString == "lsp.handle" }) {
            "An lsp.handle request should be sent to DAS"
        }
        assertEquals("123", jsonObject.get("id")?.asString)

        val responseJson = """
            {
              "id": "123",
              "result": {
                "lspResponse": {
                  "jsonrpc": "2.0",
                  "id": "123",
                  "result": null
                }
              }
            }
        """.trimIndent()

        capturedListener.onResponse(responseJson)

        val result = future.get(5, TimeUnit.SECONDS)
        assertTrue(result.isEmpty())
    }

    fun testBuildLspCapabilitiesWithCodeActions() {
        val enabledCaps = DartAnalysisServerService.buildLspCapabilities("3.14.0", true, false, true)
        val textDocEnabled = enabledCaps.getAsJsonObject("textDocument")
        assertNotNull(textDocEnabled)
        val codeAction = textDocEnabled.getAsJsonObject("codeAction")
        assertNotNull("codeAction capabilities must be present when enabled", codeAction)
        val literalSupport = codeAction.getAsJsonObject("codeActionLiteralSupport")
        assertNotNull("codeActionLiteralSupport must be present", literalSupport)
        val valueSet = literalSupport.getAsJsonObject("codeActionKind").getAsJsonArray("valueSet")
        val kinds = valueSet.map { it.asString }
        assertTrue(kinds.contains("quickfix"))
        assertTrue(kinds.contains("refactor"))
        assertTrue(kinds.contains("source.organizeImports"))
        assertEquals(true, codeAction.get("dataSupport").asBoolean)

        val disabledCaps = DartAnalysisServerService.buildLspCapabilities("3.14.0", true, false, false)
        val textDocDisabled = disabledCaps.getAsJsonObject("textDocument")
        assertFalse("codeAction capabilities should not be present when disabled", textDocDisabled.has("codeAction"))
    }

    fun testInitializeCapabilitiesIncludesCodeActionOptions() {
        val initResult = bridgeServer.initialize(org.eclipse.lsp4j.InitializeParams()).get(5, TimeUnit.SECONDS)
        val caProvider = initResult.capabilities.codeActionProvider
        assertNotNull("codeActionProvider capability must be set", caProvider)
        assertTrue("codeActionProvider should be CodeActionOptions", caProvider.isRight)
        assertEquals(
            listOf(
                org.eclipse.lsp4j.CodeActionKind.QuickFix,
                org.eclipse.lsp4j.CodeActionKind.Refactor,
                org.eclipse.lsp4j.CodeActionKind.Source,
                org.eclipse.lsp4j.CodeActionKind.SourceOrganizeImports,
            ),
            caProvider.right.codeActionKinds,
        )
    }

    fun testLspMethodExperimentalFeatures() {
        val experimentalNames = LspMethod.getExperimentalFeatures().mapNotNull { it.presentableName }
        assertTrue("Experimental features list should contain 'code actions'", experimentalNames.contains("code actions"))
        assertTrue("Experimental features list should contain 'errors and warnings'", experimentalNames.contains("errors and warnings"))
        assertFalse("SIGNATURE_HELP should not be experimental", LspMethod.getExperimentalFeatures().contains(LspMethod.SIGNATURE_HELP))
        assertFalse("DOCUMENT_HIGHLIGHT should not be experimental", LspMethod.getExperimentalFeatures().contains(LspMethod.DOCUMENT_HIGHLIGHT))
        assertFalse("REANALYZE should not be experimental", LspMethod.getExperimentalFeatures().contains(LspMethod.REANALYZE))
        assertEquals(LspMethod.REANALYZE, LspMethod.fromMethod("dart/reanalyze"))
    }

    fun testBuildLspCapabilitiesIncludesCompletion() {
        val lspCapabilitiesOlder = DartAnalysisServerService.buildLspCapabilities("3.8.0")
        val textDocumentOlder = lspCapabilitiesOlder.getAsJsonObject("textDocument")
        assertNotNull(textDocumentOlder)
        assertNull(textDocumentOlder.getAsJsonObject("completion"))
        assertFalse(DartAnalysisServerService.isDartSdkVersionSufficientForLspCompletion("3.8.0"))

        val lspCapabilitiesSufficient = DartAnalysisServerService.buildLspCapabilities("3.14.0-226.0.dev")
        val textDocumentSufficient = lspCapabilitiesSufficient.getAsJsonObject("textDocument")
        assertNotNull(textDocumentSufficient)
        val completion = textDocumentSufficient.getAsJsonObject("completion")
        assertNotNull(completion)
        val completionItem = completion.getAsJsonObject("completionItem")
        assertNotNull(completionItem)
        assertTrue(completionItem.get("snippetSupport").asBoolean)
        assertTrue(completionItem.get("labelDetailsSupport").asBoolean)
        assertTrue(completionItem.get("deprecatedSupport").asBoolean)
        assertTrue(completionItem.get("insertReplaceSupport").asBoolean)
        assertTrue(DartAnalysisServerService.isDartSdkVersionSufficientForLspCompletion("3.14.0-226.0.dev"))
        assertTrue(DartAnalysisServerService.isDartSdkVersionSufficientForLspCompletion("3.15.0"))
    }

    fun testInitialize_semanticTokensProvider_notAdvertisedWhenLegendNotProvided() {
        val das = DartAnalysisServerService.getInstance(project)
        bridgeServer.isLspHighlightingEnabled = { true }
        bridgeServer.legendTimeoutMs = 10_000L

        // 1. Enabled, server active, DAS responds to server.setClientCapabilities with no legend:
        val future = bridgeServer.initialize(InitializeParams())
        assertFalse(
            "initialize() should await DAS capabilities response when highlighting is enabled and legend is pending",
            future.isDone,
        )
        val jsonConsumer = requireNotNull(capturedConsumer as? JsonConsumer) {
            "server.setClientCapabilities consumer should be captured"
        }
        jsonConsumer.onResponse(JsonObject(), null)
        assertTrue("DAS legend future should complete immediately on empty capabilities response", das.semanticTokensLegendFuture.isDone)
        assertTrue("initialize() future should complete immediately after DAS response", future.isDone)

        val result = future.get(1, TimeUnit.SECONDS)
        assertNotNull(result)
        val capabilities = result.capabilities
        assertNotNull(capabilities)
        assertNull("Semantic tokens provider should not be advertised if DAS did not provide a legend", capabilities.semanticTokensProvider)
        assertFalse(bridgeServer.isSemanticTokensAdvertised)
        assertFalse(das.isSemanticTokensAdvertised)

        // 2. Enabled, legendFuture already completed with null (legendFuture.isDone branch):
        assertTrue(das.semanticTokensLegendFuture.isDone)
        val cachedNullFuture = bridgeServer.initialize(InitializeParams())
        assertTrue("initialize() should complete immediately when legendFuture is already done", cachedNullFuture.isDone)
        val cachedNullResult = cachedNullFuture.get(1, TimeUnit.SECONDS)
        assertNull(cachedNullResult.capabilities?.semanticTokensProvider)
        assertFalse(bridgeServer.isSemanticTokensAdvertised)
        assertFalse(das.isSemanticTokensAdvertised)

        // 3. Enabled, server inactive (!das.isServerProcessActive fallback branch):
        das.setServer(null)
        assertFalse(das.isServerProcessActive)
        assertFalse(das.semanticTokensLegendFuture.isDone)
        val inactiveFuture = bridgeServer.initialize(InitializeParams())
        assertTrue("initialize() should complete immediately when DAS process is inactive", inactiveFuture.isDone)
        val inactiveResult = inactiveFuture.get(1, TimeUnit.SECONDS)
        assertNull(inactiveResult.capabilities?.semanticTokensProvider)
        assertFalse(bridgeServer.isSemanticTokensAdvertised)
        assertFalse(das.isSemanticTokensAdvertised)
    }

    fun testInitialize_semanticTokensProvider_notAdvertisedWhenHighlightingDisabled() {
        val das = DartAnalysisServerService.getInstance(project)
        das.semanticTokensLegend = SemanticTokensLegend(listOf("class", "method"), listOf("declaration", "static"))
        bridgeServer.isLspHighlightingEnabled = { false }

        // Even when DAS already populated a valid legend, disabled highlighting must not advertise it.
        val result = bridgeServer.initialize(InitializeParams()).get(5, TimeUnit.SECONDS)
        assertNull(
            "Semantic tokens provider must not be advertised when LSP highlighting is disabled",
            result.capabilities?.semanticTokensProvider,
        )
        assertFalse(bridgeServer.isSemanticTokensAdvertised)
        assertFalse(das.isSemanticTokensAdvertised)

        // When disabled and legendFuture is still pending, initialize() must short-circuit without waiting.
        das.semanticTokensLegend = null
        assertFalse(das.semanticTokensLegendFuture.isDone)
        bridgeServer.legendTimeoutMs = 5_000L
        val pendingDisabledFuture = bridgeServer.initialize(InitializeParams())
        assertTrue("initialize() should complete immediately when LSP highlighting is disabled", pendingDisabledFuture.isDone)
        assertNull(pendingDisabledFuture.get(1, TimeUnit.SECONDS).capabilities?.semanticTokensProvider)
        assertFalse(das.semanticTokensLegendFuture.isDone)
        assertFalse(bridgeServer.isSemanticTokensAdvertised)
        assertFalse(das.isSemanticTokensAdvertised)
    }

    fun testInitialize_semanticTokensProvider_endToEndTimeoutAndLateLegend() {
        val das = DartAnalysisServerService.getInstance(project)
        bridgeServer.isLspHighlightingEnabled = { true }
        bridgeServer.legendTimeoutMs = 50L
        assertTrue("DAS process must be active to exercise the legend timeout branch", das.isServerProcessActive)
        assertFalse(das.semanticTokensLegendFuture.isDone)

        // Leave server.setClientCapabilities unanswered so initialize() hits the timeout branch end-to-end.
        // Wait timeout (2s) is well above 50ms (flake-free) yet below DEFAULT_LEGEND_TIMEOUT_MS (3s).
        val timedOutResult = bridgeServer.initialize(InitializeParams()).get(2, TimeUnit.SECONDS)
        assertNotNull(timedOutResult.capabilities)
        assertNull(
            "Semantic tokens provider should not be advertised when legend wait times out",
            timedOutResult.capabilities.semanticTokensProvider,
        )
        assertTrue(
            "Other capabilities (e.g. hoverProvider) must still be advertised after legend timeout",
            timedOutResult.capabilities.hoverProvider?.left == true,
        )
        assertFalse(bridgeServer.isSemanticTokensAdvertised)
        assertFalse(das.isSemanticTokensAdvertised)
        assertFalse(
            "Shared DAS legend future must remain uncompleted after initialize() times out",
            das.semanticTokensLegendFuture.isDone,
        )

        // Deliver the delayed DAS capabilities response and verify a subsequent initialize() picks it up.
        val delayedConsumer = requireNotNull(capturedConsumer as? JsonConsumer) {
            "server.setClientCapabilities consumer should be captured"
        }
        val lateLegendJson = JsonParser.parseString(
            """
            {
              "lspCapabilities": {
                "semanticTokensProvider": {
                  "legend": {
                    "tokenTypes": ["class", "method"],
                    "tokenModifiers": ["declaration", "static"]
                  }
                }
              }
            }
            """.trimIndent(),
        ).asJsonObject
        delayedConsumer.onResponse(lateLegendJson, null)

        assertTrue(das.semanticTokensLegendFuture.isDone)
        val retryResult = bridgeServer.initialize(InitializeParams()).get(5, TimeUnit.SECONDS)
        val advertisedLegend = retryResult.capabilities?.semanticTokensProvider?.legend
        assertNotNull("Subsequent initialize() should advertise the delayed DAS legend", advertisedLegend)
        assertEquals(listOf("class", "method"), advertisedLegend?.tokenTypes)
        assertEquals(listOf("declaration", "static"), advertisedLegend?.tokenModifiers)
        assertTrue(bridgeServer.isSemanticTokensAdvertised)
        assertTrue(das.isSemanticTokensAdvertised)
    }

    fun testInitialize_semanticTokensProvider_endToEndMalformedAndErrorResponses() {
        val das = DartAnalysisServerService.getInstance(project)
        bridgeServer.isLspHighlightingEnabled = { true }
        bridgeServer.legendTimeoutMs = 10_000L

        val badResponses: List<Pair<String, (JsonConsumer) -> Unit>> = listOf(
            "non-object legend" to { consumer ->
                consumer.onResponse(
                    JsonParser.parseString("""{"lspCapabilities":{"semanticTokensProvider":{"legend":"invalid"}}}""").asJsonObject,
                    null,
                )
            },
            "empty tokenTypes array" to { consumer ->
                consumer.onResponse(
                    JsonParser.parseString(
                        """{"lspCapabilities":{"semanticTokensProvider":{"legend":{"tokenTypes":[],"tokenModifiers":["static"]}}}}""",
                    ).asJsonObject,
                    null,
                )
            },
            "non-string elements inside tokenTypes" to { consumer ->
                consumer.onResponse(
                    JsonParser.parseString(
                        """{"lspCapabilities":{"semanticTokensProvider":{"legend":{"tokenTypes":[null,{"bad":1}]}}}}""",
                    ).asJsonObject,
                    null,
                )
            },
            "DAS request error" to { consumer ->
                consumer.onResponse(null, RequestError("SERVER_ERROR", "Capabilities failed", null))
            },
        )

        for ((label, deliverResponse) in badResponses) {
            // Pre-advertise a valid legend and re-mark DAS advertised after clearing the legend so we
            // prove initialize() itself resets both bridge and DAS advertised flags to false.
            das.semanticTokensLegend = SemanticTokensLegend(listOf("class"), listOf("declaration"))
            val advertisedInit = bridgeServer.initialize(InitializeParams()).get(5, TimeUnit.SECONDS)
            assertNotNull("Precondition failed for '$label'", advertisedInit.capabilities?.semanticTokensProvider)

            das.semanticTokensLegend = null
            das.setSemanticTokensAdvertised(true)
            assertTrue("Precondition failed for '$label'", bridgeServer.isSemanticTokensAdvertised)
            assertTrue("Precondition failed for '$label'", das.isSemanticTokensAdvertised)
            capturedConsumer = null
            val future = bridgeServer.initialize(InitializeParams())
            assertFalse("initialize() should wait for DAS response in '$label'", future.isDone)

            val consumer = requireNotNull(capturedConsumer as? JsonConsumer) {
                "server.setClientCapabilities consumer should be captured for '$label'"
            }
            deliverResponse(consumer)
            assertTrue("DAS legend future must complete immediately for '$label'", das.semanticTokensLegendFuture.isDone)
            assertTrue("initialize() future must complete immediately for '$label'", future.isDone)

            val result = future.get(1, TimeUnit.SECONDS)
            assertNull("Semantic tokens should not be advertised for '$label'", result.capabilities?.semanticTokensProvider)
            assertNull("Legend should remain null for '$label'", das.semanticTokensLegend)
            assertFalse("bridgeServer.isSemanticTokensAdvertised should reset for '$label'", bridgeServer.isSemanticTokensAdvertised)
            assertFalse("das.isSemanticTokensAdvertised should reset for '$label'", das.isSemanticTokensAdvertised)
        }
    }

    fun testInitialize_semanticTokensDynamicLegendFromDas() {
        val dasLegendTypes = listOf(
            "annotation", "class", "comment", "method", "variable",
            "parameter", "enum", "enumMember", "type", "source",
            "property", "keyword", "label", "namespace", "boolean",
            "number", "string", "function", "typeParameter"
        )
        val dasLegendModifiers = listOf(
            "documentation", "constructor", "declaration", "importPrefix",
            "instance", "static", "escape", "annotation", "control",
            "label", "interpolation", "source", "void", "wildcard"
        )
        val das = DartAnalysisServerService.getInstance(project)
        das.semanticTokensLegend = SemanticTokensLegend(dasLegendTypes, dasLegendModifiers)
        bridgeServer.isLspHighlightingEnabled = { true }

        val future = bridgeServer.initialize(InitializeParams())
        val result = future.get(5, TimeUnit.SECONDS)
        assertNotNull(result)
        val legend = result.capabilities?.semanticTokensProvider?.legend
        assertNotNull(legend)
        assertEquals(dasLegendTypes, legend!!.tokenTypes)
        assertEquals(dasLegendModifiers, legend.tokenModifiers)
        assertTrue("Legend should contain standard types like 'class'", legend.tokenTypes.contains(SemanticTokenTypes.Class))
        assertTrue("Legend should contain Dart custom type 'annotation'", legend.tokenTypes.contains("annotation"))
        assertTrue("Legend should contain modifier 'declaration'", legend.tokenModifiers.contains(SemanticTokenModifiers.Declaration))
        assertTrue("Legend should contain custom modifier 'constructor'", legend.tokenModifiers.contains("constructor"))
        assertTrue(bridgeServer.isSemanticTokensAdvertised)
        assertTrue(DartAnalysisServerService.getInstance(project).isSemanticTokensAdvertised)
    }

    fun testUpdateClientCapabilities_parsesSemanticTokensLegendFromDas() {
        val responseJson = """
            {
              "lspCapabilities": {
                "semanticTokensProvider": {
                  "legend": {
                    "tokenTypes": ["annotation", "class", "customType"],
                    "tokenModifiers": ["documentation", "customModifier"]
                  },
                  "full": { "delta": false },
                  "range": true
                }
              }
            }
        """.trimIndent()
        val resultObj = JsonParser.parseString(responseJson).asJsonObject
        val das = DartAnalysisServerService.getInstance(project)
        das.handleClientCapabilitiesResponse(resultObj, null)

        val legend = das.semanticTokensLegend
        assertNotNull("Dynamic legend should be parsed from DAS capabilities response", legend)
        assertEquals(listOf("annotation", "class", "customType"), legend!!.tokenTypes)
        assertEquals(listOf("documentation", "customModifier"), legend.tokenModifiers)
    }

    fun testUpdateClientCapabilities_endToEnd() {
        val das = DartAnalysisServerService.getInstance(project)
        das.semanticTokensLegend = null

        das.updateClientCapabilities()

        val setCapsReq = capturedRequests.find { it.get("method")?.asString == "server.setClientCapabilities" }
        assertNotNull("server.setClientCapabilities request should be sent", setCapsReq)
        assertNotNull("Consumer should be captured", capturedConsumer)

        val responseJson = """
            {
              "lspCapabilities": {
                "semanticTokensProvider": {
                  "legend": {
                    "tokenTypes": ["class", "method", "variable"],
                    "tokenModifiers": ["declaration", "static"]
                  },
                  "full": { "delta": false },
                  "range": true
                }
              }
            }
        """.trimIndent()
        val resultObj = JsonParser.parseString(responseJson).asJsonObject

        val jsonConsumer = capturedConsumer as JsonConsumer
        jsonConsumer.onResponse(resultObj, null)

        val legend = das.semanticTokensLegend
        assertNotNull("Dynamic legend should be set on DAS", legend)
        assertEquals(listOf("class", "method", "variable"), legend?.tokenTypes)
        assertEquals(listOf("declaration", "static"), legend?.tokenModifiers)

        val futureLegend = das.semanticTokensLegendFuture.get(5, TimeUnit.SECONDS)
        assertEquals(legend, futureLegend)
    }

    fun testUpdateClientCapabilities_handlesMissingLspCapabilitiesGracefully() {
        val das = DartAnalysisServerService.getInstance(project)
        das.updateClientCapabilities()

        val jsonConsumer = capturedConsumer as JsonConsumer
        jsonConsumer.onResponse(JsonObject(), null)

        assertNull("Legend should be null when lspCapabilities is missing", das.semanticTokensLegend)
        val futureLegend = das.semanticTokensLegendFuture.get(5, TimeUnit.SECONDS)
        assertNull("Future should resolve to null when lspCapabilities is missing", futureLegend)
    }

    fun testUpdateClientCapabilities_handlesRequestErrorGracefully() {
        val das = DartAnalysisServerService.getInstance(project)
        das.updateClientCapabilities()

        val jsonConsumer = capturedConsumer as JsonConsumer
        jsonConsumer.onResponse(null, RequestError("SERVER_ERROR", "Error message", null))

        assertNull("Legend should be null on request error", das.semanticTokensLegend)
        val futureLegend = das.semanticTokensLegendFuture.get(5, TimeUnit.SECONDS)
        assertNull("Future should resolve to null on request error", futureLegend)
    }

    fun testSemanticTokensFull_success() {
        val params = SemanticTokensParams(TextDocumentIdentifier("file:///test.dart"))
        val future = bridgeServer.semanticTokensFull(params)

        val jsonObject = capturedRequests.find { it.get("method")?.asString == "lsp.handle" }
        assertNotNull("An lsp.handle request should be sent to DAS", jsonObject)
        assertEquals("123", jsonObject!!.get("id").asString)

        val lspMessage = jsonObject.getAsJsonObject("params").getAsJsonObject("lspMessage")
        assertEquals("123", lspMessage.get("id").asString)
        assertEquals("textDocument/semanticTokens/full", lspMessage.get("method").asString)

        val responseJson = """
            {
              "id": "123",
              "result": {
                "lspResponse": {
                  "jsonrpc": "2.0",
                  "id": "123",
                  "result": {
                    "data": [0, 4, 3, 0, 0, 1, 2, 5, 1, 2]
                  }
                }
              }
            }
        """.trimIndent()

        capturedListener.onResponse(responseJson)

        val result = future.get(5, TimeUnit.SECONDS)
        assertNotNull(result)
        assertEquals(listOf(0, 4, 3, 0, 0, 1, 2, 5, 1, 2), result.data)
    }

    fun testSemanticTokensFull_errorReturnsNull() {
        val params = SemanticTokensParams(TextDocumentIdentifier("file:///test.dart"))
        val future = bridgeServer.semanticTokensFull(params)

        val responseJson = """
            {
              "id": "123",
              "result": {
                "lspResponse": {
                  "jsonrpc": "2.0",
                  "id": "123",
                  "error": {
                    "code": -32601,
                    "message": "Method not found"
                  }
                }
              }
            }
        """.trimIndent()

        capturedListener.onResponse(responseJson)

        val result = future.get(5, TimeUnit.SECONDS)
        assertNull("DAS error on semanticTokensFull should gracefully complete with null", result)
    }

    fun testDartLspSemanticTokensSupport_shouldAskServerForSemanticTokens() {
        val dartFile = myFixture.configureByText("test.dart", "class Foo {}")
        assertTrue("Should ask server for .dart files", DartLspSemanticTokensSupport.shouldAskServerForSemanticTokens(dartFile))

        val txtFile = myFixture.configureByText("test.txt", "some text")
        assertFalse("Should not ask server for .txt files", DartLspSemanticTokensSupport.shouldAskServerForSemanticTokens(txtFile))
    }

    fun testDartLspSemanticTokensSupport_getTextAttributesKey() {
        val cases = listOf(
            // Types & Classes
            Triple(SemanticTokenTypes.Class, emptyList<String>(), DartSyntaxHighlighterColors.CLASS),
            Triple(SemanticTokenTypes.Class, listOf("constructor"), DartSyntaxHighlighterColors.CONSTRUCTOR),
            Triple(SemanticTokenTypes.Class, listOf("constructor", SemanticTokenModifiers.Declaration), DartSyntaxHighlighterColors.CONSTRUCTOR),
            Triple(SemanticTokenTypes.Class, listOf("annotation"), DartSyntaxHighlighterColors.ANNOTATION),
            Triple(SemanticTokenTypes.Enum, emptyList(), DartSyntaxHighlighterColors.ENUM),
            Triple(SemanticTokenTypes.EnumMember, emptyList(), DartSyntaxHighlighterColors.ENUM_CONSTANT),
            Triple(SemanticTokenTypes.TypeParameter, emptyList(), DartSyntaxHighlighterColors.TYPE_PARAMETER),
            Triple(SemanticTokenTypes.Type, emptyList(), DartSyntaxHighlighterColors.TYPE_NAME_DYNAMIC),
            Triple(SemanticTokenTypes.Type, listOf("typeAlias"), DartSyntaxHighlighterColors.TYPE_ALIAS),
            Triple(SemanticTokenTypes.Type, listOf("functionTypeAlias"), DartSyntaxHighlighterColors.FUNCTION_TYPE_ALIAS),
            Triple(SemanticTokenTypes.Class, listOf("mixin"), DartSyntaxHighlighterColors.MIXIN),
            Triple(SemanticTokenTypes.Class, listOf("extension"), DartSyntaxHighlighterColors.EXTENSION),
            Triple(SemanticTokenTypes.Class, listOf("extensionType"), DartSyntaxHighlighterColors.EXTENSION_TYPE),

            // Methods & Constructors
            Triple(SemanticTokenTypes.Method, listOf("constructor"), DartSyntaxHighlighterColors.CONSTRUCTOR),
            Triple(SemanticTokenTypes.Method, listOf("constructor", SemanticTokenModifiers.Declaration), DartSyntaxHighlighterColors.CONSTRUCTOR),
            Triple(SemanticTokenTypes.Method, listOf("constructor", "annotation"), DartSyntaxHighlighterColors.ANNOTATION),
            Triple(SemanticTokenTypes.Method, listOf(SemanticTokenModifiers.Static, SemanticTokenModifiers.Declaration), DartSyntaxHighlighterColors.STATIC_METHOD_DECLARATION),
            Triple(SemanticTokenTypes.Method, listOf(SemanticTokenModifiers.Static), DartSyntaxHighlighterColors.STATIC_METHOD_REFERENCE),
            Triple(SemanticTokenTypes.Method, listOf("instance", SemanticTokenModifiers.Declaration), DartSyntaxHighlighterColors.INSTANCE_METHOD_DECLARATION),
            Triple(SemanticTokenTypes.Method, listOf("instance"), DartSyntaxHighlighterColors.INSTANCE_METHOD_REFERENCE),
            Triple(SemanticTokenTypes.Method, listOf("constructor", "tearOff"), DartSyntaxHighlighterColors.CONSTRUCTOR_TEAR_OFF),
            Triple(SemanticTokenTypes.Method, listOf(SemanticTokenModifiers.Static, "tearOff"), DartSyntaxHighlighterColors.STATIC_METHOD_TEAR_OFF),
            Triple(SemanticTokenTypes.Method, listOf("instance", "tearOff"), DartSyntaxHighlighterColors.INSTANCE_METHOD_TEAR_OFF),

            // Functions
            Triple(SemanticTokenTypes.Function, listOf(SemanticTokenModifiers.Static, SemanticTokenModifiers.Declaration), DartSyntaxHighlighterColors.TOP_LEVEL_FUNCTION_DECLARATION),
            Triple(SemanticTokenTypes.Function, listOf(SemanticTokenModifiers.Declaration), DartSyntaxHighlighterColors.LOCAL_FUNCTION_DECLARATION),
            Triple(SemanticTokenTypes.Function, listOf(SemanticTokenModifiers.Static), DartSyntaxHighlighterColors.TOP_LEVEL_FUNCTION_REFERENCE),
            Triple(SemanticTokenTypes.Function, listOf(SemanticTokenModifiers.Static, "tearOff"), DartSyntaxHighlighterColors.TOP_LEVEL_FUNCTION_TEAR_OFF),
            Triple(SemanticTokenTypes.Function, emptyList(), DartSyntaxHighlighterColors.LOCAL_FUNCTION_REFERENCE),
            Triple(SemanticTokenTypes.Function, listOf("tearOff"), DartSyntaxHighlighterColors.LOCAL_FUNCTION_TEAR_OFF),

            // Properties (Getters / Setters)
            Triple(SemanticTokenTypes.Property, listOf(SemanticTokenModifiers.Static, SemanticTokenModifiers.Declaration), DartSyntaxHighlighterColors.STATIC_GETTER_DECLARATION),
            Triple(SemanticTokenTypes.Property, listOf(SemanticTokenModifiers.Static), DartSyntaxHighlighterColors.STATIC_GETTER_REFERENCE),
            Triple(SemanticTokenTypes.Property, listOf("instance", SemanticTokenModifiers.Declaration), DartSyntaxHighlighterColors.INSTANCE_GETTER_DECLARATION),
            Triple(SemanticTokenTypes.Property, listOf("instance"), DartSyntaxHighlighterColors.INSTANCE_GETTER_REFERENCE),
            Triple(SemanticTokenTypes.Property, listOf(SemanticTokenModifiers.Declaration), DartSyntaxHighlighterColors.TOP_LEVEL_GETTER_DECLARATION),
            Triple(SemanticTokenTypes.Property, emptyList(), DartSyntaxHighlighterColors.TOP_LEVEL_GETTER_REFERENCE),

            // Variables & Fields
            Triple(SemanticTokenTypes.Variable, listOf("importPrefix"), DartSyntaxHighlighterColors.IMPORT_PREFIX),
            Triple(SemanticTokenTypes.Variable, listOf(SemanticTokenModifiers.Static, SemanticTokenModifiers.Declaration), DartSyntaxHighlighterColors.STATIC_FIELD_DECLARATION),
            Triple(SemanticTokenTypes.Variable, listOf(SemanticTokenModifiers.Static), DartSyntaxHighlighterColors.STATIC_FIELD_DECLARATION),
            Triple(SemanticTokenTypes.Variable, listOf("instance", SemanticTokenModifiers.Declaration), DartSyntaxHighlighterColors.INSTANCE_FIELD_DECLARATION),
            Triple(SemanticTokenTypes.Variable, listOf("instance"), DartSyntaxHighlighterColors.INSTANCE_FIELD_REFERENCE),
            Triple(SemanticTokenTypes.Variable, listOf(SemanticTokenModifiers.Declaration), DartSyntaxHighlighterColors.LOCAL_VARIABLE_DECLARATION),
            Triple(SemanticTokenTypes.Variable, listOf(SemanticTokenModifiers.Declaration, "wildcard"), DartSyntaxHighlighterColors.LOCAL_VARIABLE_DECLARATION),
            Triple(SemanticTokenTypes.Variable, emptyList(), DartSyntaxHighlighterColors.LOCAL_VARIABLE_REFERENCE),

            // Parameters, Annotations, Labels, Namespaces, Keywords, Identifiers
            Triple(SemanticTokenTypes.Parameter, listOf(SemanticTokenModifiers.Declaration), DartSyntaxHighlighterColors.PARAMETER_DECLARATION),
            Triple(SemanticTokenTypes.Parameter, emptyList(), DartSyntaxHighlighterColors.PARAMETER_REFERENCE),
            Triple(SemanticTokenTypes.Parameter, listOf("label"), DartSyntaxHighlighterColors.PARAMETER_REFERENCE),
            Triple("annotation", emptyList(), DartSyntaxHighlighterColors.ANNOTATION),
            Triple("label", emptyList(), DartSyntaxHighlighterColors.LABEL),
            Triple("label", listOf(SemanticTokenModifiers.Declaration), DartSyntaxHighlighterColors.LABEL),
            Triple(SemanticTokenTypes.Namespace, emptyList(), DartSyntaxHighlighterColors.LIBRARY_NAME),
            Triple(SemanticTokenTypes.Keyword, emptyList(), DartSyntaxHighlighterColors.KEYWORD),
            Triple(SemanticTokenTypes.Keyword, listOf("control"), DartSyntaxHighlighterColors.KEYWORD),
            Triple(SemanticTokenTypes.Keyword, listOf("void"), DartSyntaxHighlighterColors.KEYWORD),
            Triple("source", emptyList(), DartSyntaxHighlighterColors.IDENTIFIER),

            // Strings & Escapes
            Triple(SemanticTokenTypes.String, listOf("escape"), DartSyntaxHighlighterColors.VALID_STRING_ESCAPE),

            // Handled by local lexer (must return null)
            Triple(SemanticTokenTypes.String, emptyList(), null),
            Triple(SemanticTokenTypes.Comment, emptyList(), null),
            Triple(SemanticTokenTypes.Comment, listOf(SemanticTokenModifiers.Documentation), null),
            Triple(SemanticTokenTypes.Number, emptyList(), null),
            Triple(SemanticTokenTypes.Operator, emptyList(), null),
            Triple("boolean", emptyList(), null),
        )

        for ((type, modifiers, expected) in cases) {
            assertEquals("Failed for type=$type, modifiers=$modifiers", expected, DartLspSemanticTokensSupport.getTextAttributesKey(type, modifiers))
        }
    }

    /**
     * Drives [DartLspSemanticTokensSupport.getTextAttributesKey] from DAS's `mapping.dart`
     * (`HighlightRegionType` -> semantic token type + modifiers) and `computer_highlights.dart`
     * constructor overrides, asserting parity with legacy [DartAnnotator.HIGHLIGHTING_TYPE_MAP]
     * except for documented wire-format collisions.
     *
     * Kept separate from [testDartLspSemanticTokensSupport_getTextAttributesKey] so this parity
     * test can be deleted cleanly when [DartAnnotator] and [HighlightRegionType] are removed.
     */
    fun testDartLspSemanticTokensSupport_parityWithLegacyHighlightingTypeMap() {
        val decl = SemanticTokenModifiers.Declaration
        val stat = SemanticTokenModifiers.Static

        // Mirrors pkg/analysis_server/lib/src/lsp/semantic_tokens/mapping.dart
        // (highlightRegionTokenTypes + highlightRegionTokenModifiers), excluding
        // VALID_STRING_ESCAPE (handled locally by DartAnnotator.highlightEscapeSequences and
        // covered in testDartLspSemanticTokensSupport_getTextAttributesKey) and deprecated v1
        // TOP_LEVEL_VARIABLE.
        val dasMapping: Map<String, Pair<String, List<String>>> = mapOf(
            HighlightRegionType.ANNOTATION to ("annotation" to emptyList()),
            HighlightRegionType.CLASS to (SemanticTokenTypes.Class to emptyList()),
            HighlightRegionType.COMMENT_BLOCK to (SemanticTokenTypes.Comment to emptyList()),
            HighlightRegionType.COMMENT_DOCUMENTATION to (SemanticTokenTypes.Comment to listOf(SemanticTokenModifiers.Documentation)),
            HighlightRegionType.COMMENT_END_OF_LINE to (SemanticTokenTypes.Comment to emptyList()),
            HighlightRegionType.CONSTRUCTOR_TEAR_OFF to (SemanticTokenTypes.Method to listOf("constructor", "tearOff")),
            HighlightRegionType.DYNAMIC_LOCAL_VARIABLE_DECLARATION to (SemanticTokenTypes.Variable to listOf(decl)),
            HighlightRegionType.DYNAMIC_LOCAL_VARIABLE_REFERENCE to (SemanticTokenTypes.Variable to emptyList()),
            HighlightRegionType.DYNAMIC_PARAMETER_DECLARATION to (SemanticTokenTypes.Parameter to listOf(decl)),
            HighlightRegionType.DYNAMIC_PARAMETER_REFERENCE to (SemanticTokenTypes.Parameter to emptyList()),
            HighlightRegionType.ENUM to (SemanticTokenTypes.Enum to emptyList()),
            HighlightRegionType.ENUM_CONSTANT to (SemanticTokenTypes.EnumMember to emptyList()),
            HighlightRegionType.EXTENSION to (SemanticTokenTypes.Class to listOf("extension")),
            HighlightRegionType.EXTENSION_TYPE to (SemanticTokenTypes.Class to listOf("extensionType")),
            HighlightRegionType.FUNCTION_TYPE_ALIAS to (SemanticTokenTypes.Type to listOf("functionTypeAlias")),
            HighlightRegionType.IDENTIFIER_DEFAULT to ("source" to emptyList()),
            HighlightRegionType.IMPORT_PREFIX to (SemanticTokenTypes.Variable to listOf("importPrefix")),
            HighlightRegionType.INSTANCE_FIELD_DECLARATION to (SemanticTokenTypes.Variable to listOf(decl, "instance")),
            HighlightRegionType.INSTANCE_FIELD_REFERENCE to (SemanticTokenTypes.Variable to listOf("instance")),
            HighlightRegionType.INSTANCE_GETTER_DECLARATION to (SemanticTokenTypes.Property to listOf(decl, "instance")),
            HighlightRegionType.INSTANCE_GETTER_REFERENCE to (SemanticTokenTypes.Property to listOf("instance")),
            HighlightRegionType.INSTANCE_METHOD_DECLARATION to (SemanticTokenTypes.Method to listOf(decl, "instance")),
            HighlightRegionType.INSTANCE_METHOD_REFERENCE to (SemanticTokenTypes.Method to listOf("instance")),
            HighlightRegionType.INSTANCE_METHOD_TEAR_OFF to (SemanticTokenTypes.Method to listOf("instance", "tearOff")),
            HighlightRegionType.INSTANCE_SETTER_DECLARATION to (SemanticTokenTypes.Property to listOf(decl, "instance")),
            HighlightRegionType.INSTANCE_SETTER_REFERENCE to (SemanticTokenTypes.Property to listOf("instance")),
            HighlightRegionType.KEYWORD to (SemanticTokenTypes.Keyword to emptyList()),
            HighlightRegionType.LABEL to ("label" to emptyList()),
            HighlightRegionType.LIBRARY_NAME to (SemanticTokenTypes.Namespace to emptyList()),
            HighlightRegionType.LITERAL_BOOLEAN to ("boolean" to emptyList()),
            HighlightRegionType.LITERAL_DOUBLE to (SemanticTokenTypes.Number to emptyList()),
            HighlightRegionType.LITERAL_INTEGER to (SemanticTokenTypes.Number to emptyList()),
            HighlightRegionType.LITERAL_STRING to (SemanticTokenTypes.String to emptyList()),
            HighlightRegionType.LOCAL_FUNCTION_DECLARATION to (SemanticTokenTypes.Function to listOf(decl)),
            HighlightRegionType.LOCAL_FUNCTION_REFERENCE to (SemanticTokenTypes.Function to emptyList()),
            HighlightRegionType.LOCAL_FUNCTION_TEAR_OFF to (SemanticTokenTypes.Function to listOf("tearOff")),
            HighlightRegionType.LOCAL_VARIABLE_DECLARATION to (SemanticTokenTypes.Variable to listOf(decl)),
            HighlightRegionType.LOCAL_VARIABLE_REFERENCE to (SemanticTokenTypes.Variable to emptyList()),
            HighlightRegionType.MIXIN to (SemanticTokenTypes.Class to listOf("mixin")),
            HighlightRegionType.PARAMETER_DECLARATION to (SemanticTokenTypes.Parameter to listOf(decl)),
            HighlightRegionType.PARAMETER_REFERENCE to (SemanticTokenTypes.Parameter to emptyList()),
            HighlightRegionType.STATIC_FIELD_DECLARATION to (SemanticTokenTypes.Variable to listOf(decl, stat)),
            HighlightRegionType.STATIC_GETTER_DECLARATION to (SemanticTokenTypes.Property to listOf(decl, stat)),
            HighlightRegionType.STATIC_GETTER_REFERENCE to (SemanticTokenTypes.Property to listOf(stat)),
            HighlightRegionType.STATIC_METHOD_DECLARATION to (SemanticTokenTypes.Method to listOf(decl, stat)),
            HighlightRegionType.STATIC_METHOD_REFERENCE to (SemanticTokenTypes.Method to listOf(stat)),
            HighlightRegionType.STATIC_METHOD_TEAR_OFF to (SemanticTokenTypes.Method to listOf(stat, "tearOff")),
            HighlightRegionType.STATIC_SETTER_DECLARATION to (SemanticTokenTypes.Property to listOf(decl, stat)),
            HighlightRegionType.STATIC_SETTER_REFERENCE to (SemanticTokenTypes.Property to listOf(stat)),
            HighlightRegionType.TOP_LEVEL_FUNCTION_DECLARATION to (SemanticTokenTypes.Function to listOf(decl, stat)),
            HighlightRegionType.TOP_LEVEL_FUNCTION_REFERENCE to (SemanticTokenTypes.Function to listOf(stat)),
            HighlightRegionType.TOP_LEVEL_FUNCTION_TEAR_OFF to (SemanticTokenTypes.Function to listOf(stat, "tearOff")),
            HighlightRegionType.TOP_LEVEL_GETTER_DECLARATION to (SemanticTokenTypes.Property to listOf(decl)),
            HighlightRegionType.TOP_LEVEL_GETTER_REFERENCE to (SemanticTokenTypes.Property to emptyList()),
            HighlightRegionType.TOP_LEVEL_SETTER_DECLARATION to (SemanticTokenTypes.Property to listOf(decl)),
            HighlightRegionType.TOP_LEVEL_SETTER_REFERENCE to (SemanticTokenTypes.Property to emptyList()),
            HighlightRegionType.TOP_LEVEL_VARIABLE_DECLARATION to (SemanticTokenTypes.Variable to listOf(decl, stat)),
            HighlightRegionType.TYPE_ALIAS to (SemanticTokenTypes.Type to listOf("typeAlias")),
            HighlightRegionType.TYPE_NAME_DYNAMIC to (SemanticTokenTypes.Type to emptyList()),
            HighlightRegionType.TYPE_PARAMETER to (SemanticTokenTypes.TypeParameter to emptyList()),
            HighlightRegionType.UNRESOLVED_INSTANCE_MEMBER_REFERENCE to ("source" to emptyList()),
        )

        // Regions in DartAnnotator.HIGHLIGHTING_TYPE_MAP that are not in mapping.dart directly:
        // - CONSTRUCTOR: emitted directly in computer_highlights.dart as (class, [constructor]),
        //   (method, [constructor]), or (method, [constructor, declaration]).
        // - BUILT_IN: superseded in computer_highlights.dart by KEYWORD.
        val directComputerHighlightsMappings: Map<String, List<Pair<String, List<String>>>> = mapOf(
            HighlightRegionType.CONSTRUCTOR to listOf(
                SemanticTokenTypes.Class to listOf("constructor"),
                SemanticTokenTypes.Method to listOf("constructor"),
                SemanticTokenTypes.Method to listOf("constructor", decl),
            ),
            HighlightRegionType.BUILT_IN to listOf(
                SemanticTokenTypes.Keyword to emptyList(),
            ),
        )

        // Documented wire-format collisions where DAS emits identical (type, modifiers) to another region
        // (see DartLspSemanticTokensSupport comments in DartLspServerDescriptor.kt).
        val documentedWireFormatGaps: Map<String, TextAttributesKey> = mapOf(
            HighlightRegionType.INSTANCE_SETTER_DECLARATION to DartSyntaxHighlighterColors.INSTANCE_GETTER_DECLARATION,
            HighlightRegionType.INSTANCE_SETTER_REFERENCE to DartSyntaxHighlighterColors.INSTANCE_GETTER_REFERENCE,
            HighlightRegionType.STATIC_SETTER_DECLARATION to DartSyntaxHighlighterColors.STATIC_GETTER_DECLARATION,
            HighlightRegionType.STATIC_SETTER_REFERENCE to DartSyntaxHighlighterColors.STATIC_GETTER_REFERENCE,
            HighlightRegionType.TOP_LEVEL_SETTER_DECLARATION to DartSyntaxHighlighterColors.TOP_LEVEL_GETTER_DECLARATION,
            HighlightRegionType.TOP_LEVEL_SETTER_REFERENCE to DartSyntaxHighlighterColors.TOP_LEVEL_GETTER_REFERENCE,
            HighlightRegionType.DYNAMIC_LOCAL_VARIABLE_DECLARATION to DartSyntaxHighlighterColors.LOCAL_VARIABLE_DECLARATION,
            HighlightRegionType.DYNAMIC_LOCAL_VARIABLE_REFERENCE to DartSyntaxHighlighterColors.LOCAL_VARIABLE_REFERENCE,
            HighlightRegionType.DYNAMIC_PARAMETER_DECLARATION to DartSyntaxHighlighterColors.PARAMETER_DECLARATION,
            HighlightRegionType.DYNAMIC_PARAMETER_REFERENCE to DartSyntaxHighlighterColors.PARAMETER_REFERENCE,
            HighlightRegionType.TOP_LEVEL_VARIABLE_DECLARATION to DartSyntaxHighlighterColors.STATIC_FIELD_DECLARATION,
            HighlightRegionType.UNRESOLVED_INSTANCE_MEMBER_REFERENCE to DartSyntaxHighlighterColors.IDENTIFIER,
        )

        val legacyMap = DartAnnotator.getHighlightingTypeMap()

        // Every entry in DartAnnotator.HIGHLIGHTING_TYPE_MAP must be accounted for above, and the
        // mapping tables themselves must stay consistent and non-overlapping.
        assertEmpty(
            "dasMapping and directComputerHighlightsMappings must be disjoint",
            dasMapping.keys intersect directComputerHighlightsMappings.keys,
        )
        assertEmpty(
            "All documentedWireFormatGaps entries must exist in dasMapping",
            documentedWireFormatGaps.keys - dasMapping.keys,
        )
        val unaccounted = legacyMap.keys - dasMapping.keys - directComputerHighlightsMappings.keys
        assertEmpty(
            "All DartAnnotator.HIGHLIGHTING_TYPE_MAP entries must be covered by the DAS mapping parity table",
            unaccounted,
        )

        // Verify parity for all mapping.dart regions (including null lexer-delegated comment/literal regions).
        for ((regionType, tokenTuple) in dasMapping) {
            val (tokenType, modifiers) = tokenTuple
            val lspKey = DartLspSemanticTokensSupport.getTextAttributesKey(tokenType, modifiers)
            val legacyKey = legacyMap[regionType]?.let { TextAttributesKey.find(it) }
            val expectedGapKey = documentedWireFormatGaps[regionType]
            if (expectedGapKey != null) {
                assertNotNull("Documented gap $regionType should exist in legacy HIGHLIGHTING_TYPE_MAP", legacyKey)
                assertFalse(
                    "Documented wire-format gap $regionType now matches legacy key $legacyKey; remove it from documentedWireFormatGaps",
                    legacyKey == lspKey,
                )
                assertEquals(
                    "Unexpected fallback key for wire-format gap $regionType ($tokenType, $modifiers)",
                    expectedGapKey,
                    lspKey,
                )
            } else {
                assertEquals(
                    "LSP semantic token mapping for $regionType ($tokenType, $modifiers) drifted from DartAnnotator.HIGHLIGHTING_TYPE_MAP",
                    legacyKey,
                    lspKey,
                )
            }
        }

        // Verify parity for computer_highlights.dart direct overrides (CONSTRUCTOR, BUILT_IN).
        for ((regionType, tuples) in directComputerHighlightsMappings) {
            val legacyKey = requireNotNull(legacyMap[regionType]?.let { TextAttributesKey.find(it) }) {
                "$regionType should be present in DartAnnotator.HIGHLIGHTING_TYPE_MAP"
            }
            for ((tokenType, modifiers) in tuples) {
                assertEquals(
                    "Direct computer_highlights.dart mapping for $regionType ($tokenType, $modifiers) drifted from legacy",
                    legacyKey,
                    DartLspSemanticTokensSupport.getTextAttributesKey(tokenType, modifiers),
                )
            }
        }
    }

    fun testPublishDiagnosticsNotification() {
        val testFile = myFixture.addFileToProject(
            "lib/test.dart",
            """
            void main() {
              int x = "string";
            }
            """.trimIndent()
        )
        val fileUri = "file://${testFile.virtualFile.path}"

        val notificationJson = """
            {
              "params": {
                "lspNotification": {
                  "jsonrpc": "2.0",
                  "method": "textDocument/publishDiagnostics",
                  "params": {
                    "uri": "$fileUri",
                    "diagnostics": [
                      {
                        "range": {
                          "start": {"line": 1, "character": 10},
                          "end": {"line": 1, "character": 18}
                        },
                        "severity": 1,
                        "code": "invalid_assignment",
                        "message": "A value of type 'String' can't be assigned to a variable of type 'int'.",
                        "source": "dart"
                      }
                    ]
                  }
                }
              }
            }
        """.trimIndent()

        capturedListener.onResponse(notificationJson)

        assertNotNull(mockClient.publishedDiagnostics)
        assertEquals(fileUri, mockClient.publishedDiagnostics?.uri)
        assertEquals(1, mockClient.publishedDiagnostics?.diagnostics?.size)
        val publishedDiag = mockClient.publishedDiagnostics?.diagnostics?.first()
        assertEquals("invalid_assignment", publishedDiag?.code?.left)
        assertEquals("A value of type 'String' can't be assigned to a variable of type 'int'.", publishedDiag?.message)
    }

    fun testPublishClosingLabelsNotification() {
        val testFile = myFixture.addFileToProject(
            "lib/widget.dart",
            """
                void main() {
                  runApp(
                    MyWidget(
                      child: Text('Hello'),
                    ),
                  );
                }
                """.trimIndent()
        )
        val fileUri = "file://${testFile.virtualFile.path}"

        val notificationJson = """
                {
                  "params": {
                    "lspNotification": {
                      "jsonrpc": "2.0",
                      "method": "dart/textDocument/publishClosingLabels",
                      "params": {
                        "uri": "$fileUri",
                        "labels": [
                          {
                            "label": "MyWidget",
                            "range": {
                              "start": {"line": 2, "character": 4},
                              "end": {"line": 4, "character": 5}
                            }
                          }
                        ]
                      }
                    }
                  }
                }
            """.trimIndent()

        // 1. Simulate the reverse notification arriving from DAS over the bridge
        capturedListener.onResponse(notificationJson)

        // 2. Verify DartBridgeLspServer forwarded the notification to the LSP client proxy
        val published = mockClient.publishedClosingLabels
        assertNotNull("dart/textDocument/publishClosingLabels should be forwarded to client", published)
        assertEquals(fileUri, published?.uri)
        val closingLabels = published?.labels ?: emptyList()
        assertEquals(1, closingLabels.size)
        assertEquals("MyWidget", closingLabels[0].label)
        assertEquals(2, closingLabels[0].range?.start?.line)
        assertEquals(4, closingLabels[0].range?.end?.line)
    }


    fun testTypeDefinitionRequest() {
        val params = TypeDefinitionParams().apply {
            textDocument = TextDocumentIdentifier("file://test.dart")
            position = Position(1, 2)
        }

        val future = bridgeServer.typeDefinition(params)

        val jsonObject = capturedRequests.find { it.get("method")?.asString == "lsp.handle" }
        assertNotNull("An lsp.handle request should be sent to DAS", jsonObject)
        assertEquals("123", jsonObject!!.get("id").asString)

        val lspMessage = jsonObject.getAsJsonObject("params").getAsJsonObject("lspMessage")
        assertEquals("123", lspMessage.get("id").asString)
        assertEquals("textDocument/typeDefinition", lspMessage.get("method").asString)

        val responseJson = """
            {
              "id": "123",
              "result": {
                "lspResponse": {
                  "jsonrpc": "2.0",
                  "id": "123",
                  "result": [
                    {
                      "targetUri": "file://target.dart",
                      "targetRange": {"start": {"line": 0, "character": 0}, "end": {"line": 10, "character": 0}},
                      "targetSelectionRange": {"start": {"line": 0, "character": 6}, "end": {"line": 0, "character": 9}}
                    }
                  ]
                }
              }
            }
        """.trimIndent()

        capturedListener.onResponse(responseJson)

        val result = future.get(5, TimeUnit.SECONDS)
        assertTrue(result.isRight)
        assertEquals(1, result.right.size)
        assertEquals("file://target.dart", result.right[0].targetUri)
    }

    fun testDirectImplementationQueryEnabledPreservesLegacyHierarchy() {
        checkImplementationRouting(true, 1)
    }

    fun testImplementationCapability() {
        assertEquals(true, bridgeServer.initialize(InitializeParams()).get(5, TimeUnit.SECONDS).capabilities.implementationProvider?.left)
    }

    fun testImplementationTransportNormalizesLocationListsAndNull() {
        for (count in listOf(0, 1, 2, -1)) {
            capturedRequests.clear()
            val params = ImplementationParams(TextDocumentIdentifier("file:///source.dart"), Position(2, 17))
            val future = bridgeServer.implementation(params)
            val sent = formattingRequestParams("textDocument/implementation")
            assertEquals("file:///source.dart", sent.getAsJsonObject("textDocument").get("uri").asString)
            assertEquals(JsonParser.parseString("""{"line":2,"character":17}"""), sent.get("position"))
            val requestId = capturedRequests.single().get("id").asString
            val location = """{"uri":"file:///target.dart","range":{"start":{"line":1,"character":7},"end":{"line":1,"character":13}}}"""
            val payload = if (count < 0) "null" else (0 until count).joinToString(",", "[", "]") { location }
            capturedListener.onResponse("""{"id":"$requestId","result":{"lspResponse":{"result":$payload}}}""")
            val result = future.get(5, TimeUnit.SECONDS)
            assertTrue(result.isLeft)
            assertEquals(count.coerceAtLeast(0), result.left.size)
            result.left.forEach {
                assertEquals("file:///target.dart", it.uri)
                assertEquals(Range(Position(1, 7), Position(1, 13)), it.range)
            }
            assertEquals(0, legacyHierarchyRequests)
        }
    }

    fun testImplementationErrorsReachCallerWithoutLegacyFallback() {
        for (code in listOf(-32601, -32603)) {
            val future = bridgeServer.implementation(ImplementationParams(
                TextDocumentIdentifier("file:///source.dart"), Position(0, 6)))
            val requestId = capturedRequests.last().get("id").asString
            capturedListener.onResponse("""{"id":"$requestId","result":{"lspResponse":{"error":{"code":$code,"message":"Unavailable"}}}}""")
            try {
                future.get(5, TimeUnit.SECONDS)
                fail("Implementation errors must reach the caller")
            } catch (error: ExecutionException) {
                val cause = error.cause as ResponseErrorException
                assertEquals(code, cause.responseError.code)
                assertEquals("Unavailable", cause.responseError.message)
            }
        }
        assertEquals(0, legacyHierarchyRequests)
    }

    fun testImplementationDisabledPreservesLegacyHierarchy() {
        checkImplementationRouting(false, 1)
    }

    private fun checkImplementationRouting(enabled: Boolean, expectedLegacyRequests: Int) {
        val previous = DartConfigurable.isExperimentalLspFeaturesEnabled(project)
        try {
            DartConfigurable.setExperimentalLspFeaturesEnabled(project, enabled)
            val file = myFixture.configureByText("source.dart", "class Source {}")
            val declaration = requireNotNull(PsiTreeUtil.findChildOfType(file, DartClass::class.java))
            assertEmpty(DefinitionsScopedSearch.search(declaration).findAll())
            assertEquals(expectedLegacyRequests, legacyHierarchyRequests)
            assertFalse("Direct Dart PSI queries must not send LSP implementation requests", capturedRequests.any {
                it.lspMethod() == "textDocument/implementation"
            })
        } finally {
            DartConfigurable.setExperimentalLspFeaturesEnabled(project, previous)
        }
    }

    fun testDefinitionResponseAfterSocketCloseMatchesExistingRpcFailure() {
        checkResponseAfterLocalSocketClose("textDocument/definition")
    }

    private fun checkResponseAfterLocalSocketClose(method: String) {
        val executor = Executors.newCachedThreadPool()
        val bridge = DartBridgeLspServer(project)
        val dasRequest = CompletableFuture<JsonObject>()
        val requestHandled = CompletableFuture<RequestMessage>()
        val attempts = CopyOnWriteArrayList<ResponseMessage>()
        val failures = CopyOnWriteArrayList<RuntimeException>()
        val failedWrites = CountDownLatch(2)
        val records = CopyOnWriteArrayList<java.util.logging.LogRecord>()
        val logger = java.util.logging.Logger.getLogger(org.eclipse.lsp4j.jsonrpc.RemoteEndpoint::class.java.name)
        val previousFilter = logger.filter
        var clientFuture: CompletableFuture<*>? = null
        capturedRequests.clear()
        requestObserver = { request -> if (request.lspMethod() == method) dasRequest.complete(request) }
        // Consume only the log caused by this fixture's captured write exception, not unrelated errors.
        // The default RemoteEndpoint exception handler remains installed and still creates the error response.
        logger.filter = java.util.logging.Filter { record ->
            val expected = failures.firstOrNull()
            if (expected != null && generateSequence(record.thrown) { it.cause }.any { it === expected }) {
                records.add(record)
                false
            } else previousFilter?.isLoggable(record) ?: true
        }
        try {
            ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { listener ->
                listener.soTimeout = 10000
                Socket().use { clientSocket ->
                    clientSocket.connect(InetSocketAddress(InetAddress.getLoopbackAddress(), listener.localPort), 5000)
                    listener.accept().use { serverSocket ->
                        val server = Launcher.Builder<LanguageClient>().setLocalService(bridge)
                            .setRemoteInterface(LanguageClient::class.java).setExecutorService(executor)
                            .setInput(serverSocket.getInputStream()).setOutput(serverSocket.getOutputStream())
                            .wrapMessages { consumer -> MessageConsumer { message ->
                                if (message is ResponseMessage) attempts.add(message)
                                try {
                                    consumer.consume(message)
                                } catch (e: RuntimeException) {
                                    if (message is ResponseMessage) {
                                        failures.add(e)
                                        failedWrites.countDown()
                                    }
                                    throw e // Let the real future chain attempt its error response.
                                }
                                if (message is RequestMessage && message.method == method) requestHandled.complete(message)
                            } }.create()
                        val client = Launcher.Builder<DartLanguageServer>().setLocalService(mockClient)
                            .setRemoteInterface(DartLanguageServer::class.java).setExecutorService(executor)
                            .setInput(clientSocket.getInputStream()).setOutput(clientSocket.getOutputStream()).create()
                        bridge.connect(server.remoteProxy)
                        server.startListening()
                        client.startListening()
                        clientFuture = client.remoteProxy.textDocumentService.definition(
                            org.eclipse.lsp4j.DefinitionParams(TextDocumentIdentifier("file:///source.dart"), Position(0, 6)))
                        val request = dasRequest.get(5, TimeUnit.SECONDS)
                        // Completion after consume proves handleRequest has installed thenAccept/exceptionally.
                        val rpc = requestHandled.get(5, TimeUnit.SECONDS)
                        assertEquals(method, rpc.method)
                        assertEquals(method, request.lspMethod())
                        assertEquals(1, capturedRequests.size)
                        val pending = DartBridgeLspServer::class.java.getDeclaredField("pendingRequests")
                            .apply { isAccessible = true }.get(bridge) as Map<*, *>
                        val dasId = request.get("id").asString
                        assertTrue(pending.containsKey(dasId))
                        assertFalse(requireNotNull(clientFuture).isDone)
                        assertEmpty(attempts)
                        serverSocket.close() // Local close, not a peer FIN: the retained output stream must fail its next write.
                        assertTrue(serverSocket.isClosed)
                        completeEmptyNavigationResponse(request)
                        assertTrue("$method must reach both actual response writes", failedWrites.await(5, TimeUnit.SECONDS))
                        assertFalse(pending.containsKey(dasId))
                        assertEquals(listOf(rpc.id, rpc.id), attempts.map { it.id })
                        assertNull(attempts[0].error)
                        assertNotNull(attempts[0].result)
                        assertEquals(ResponseErrorCode.InternalError.value, attempts[1].error.code)
                        assertEquals(2, failures.size)
                        for ((index, failure) in failures.withIndex()) {
                            val socketFailure = generateSequence<Throwable>(failure) { it.cause }
                                .filterIsInstance<java.net.SocketException>().single()
                            assertEquals("Socket closed", socketFailure.message)
                            assertTrue(failure.stackTrace.any {
                                it.className == "org.eclipse.lsp4j.jsonrpc.json.StreamMessageConsumer" && it.methodName == "consume"
                            })
                            assertTrue(failure.stackTrace.any {
                                it.className == "org.eclipse.lsp4j.jsonrpc.RemoteEndpoint" && it.methodName.contains("handleRequest")
                            })
                            println("$method rpcId=${rpc.id} dasId=$dasId responseAttempt=${index + 1} error=${attempts[index].error?.code}")
                            failure.printStackTrace(System.out)
                        }
                        assertEquals(1, records.size)
                        assertEquals(java.util.logging.Level.SEVERE, records.single().level)
                        assertSame(failures[0], generateSequence(records.single().thrown) { it.cause }
                            .first { it === failures[0] })
                    }
                }
            }
        } finally {
            // Settle locally without attempting a cancellation notification on the closed transport.
            clientFuture?.completeExceptionally(java.util.concurrent.CancellationException("Diagnostic transport closed"))
            requestObserver = null
            bridge.stop()
            executor.shutdownNow()
            try {
                assertTrue("Close diagnostic threads must terminate", executor.awaitTermination(10, TimeUnit.SECONDS))
            } finally {
                logger.filter = previousFilter
            }
        }
    }

    private fun JsonObject.lspMethod(): String? {
        val params = getAsJsonObject("params") ?: return null
        return (params.getAsJsonObject("lspMessage") ?: params.getAsJsonObject("lspNotification"))?.get("method")?.asString
    }

    private fun completeEmptyNavigationResponse(request: JsonObject) {
        val id = request.get("id").asString
        capturedListener.onResponse("""{"id":"$id","result":{"lspResponse":{"jsonrpc":"2.0","id":"$id","result":[]}}}""")
    }

    fun testSuperEnabledWithoutServerDoesNotRequestLegacyHierarchy() {
        checkSuperRouting(true)
    }

    fun testSuperDisabledPreservesLegacyHierarchy() {
        checkSuperRouting(false)
    }

    private fun checkSuperRouting(enabled: Boolean) {
        val previous = DartConfigurable.isExperimentalLspFeaturesEnabled(project)
        try {
            DartConfigurable.setExperimentalLspFeaturesEnabled(project, enabled)
            val file = myFixture.configureByText("source.dart", "class Sou<caret>rce {}")
            assertEmpty("No hierarchy work should precede the action", legacyHierarchyArguments)
            com.jetbrains.lang.dart.ide.actions.DartServerGotoSuperHandler().invoke(project, myFixture.editor, file)
            if (enabled) {
                assertEquals(0, legacyHierarchyRequests)
                assertEmpty(legacyHierarchyArguments)
            } else {
                // Routing, not supplier invocation count, is the legacy action's contract.
                assertTrue("OFF must request legacy hierarchy", legacyHierarchyArguments.isNotEmpty())
                val expected = Triple(DartAnalysisServerService.getInstance(project).getFileUri(file.virtualFile), 6, true)
                assertTrue("Unexpected legacy requests: $legacyHierarchyArguments", legacyHierarchyArguments.all { it == expected })
            }
            assertFalse("Neither OFF nor ON without a server may send a custom Super request", capturedRequests.any {
                it.get("method")?.asString == "lsp.handle" &&
                    it.getAsJsonObject("params")?.getAsJsonObject("lspMessage")?.get("method")?.asString == "dart/textDocument/super"
            })
        } finally {
            DartConfigurable.setExperimentalLspFeaturesEnabled(project, previous)
        }
    }

    fun testCanceledSuperActionDoesNotRequestLegacyHierarchy() {
        val previous = DartConfigurable.isExperimentalLspFeaturesEnabled(project)
        try {
            DartConfigurable.setExperimentalLspFeaturesEnabled(project, true)
            val file = myFixture.configureByText("source.dart", "class Sou<caret>rce {}")
            val editor = myFixture.editor
            ApplicationManager.getApplication().executeOnPooledThread {
                val indicator = com.intellij.openapi.progress.EmptyProgressIndicator()
                try {
                    com.intellij.openapi.progress.ProgressManager.getInstance().runProcess(Runnable {
                        indicator.cancel()
                        com.jetbrains.lang.dart.ide.actions.DartServerGotoSuperHandler().invoke(project, editor, file)
                    }, indicator)
                    fail("Canceled Super action must propagate cancellation")
                } catch (_: com.intellij.openapi.progress.ProcessCanceledException) {
                    // The action must not convert cancellation into legacy navigation.
                }
            }.get(5, TimeUnit.SECONDS)
            assertEquals(0, legacyHierarchyRequests)
        } finally {
            DartConfigurable.setExperimentalLspFeaturesEnabled(project, previous)
        }
    }

    fun testSuperRequestReturnsOneNativeLocation() {
        val params = org.eclipse.lsp4j.TextDocumentPositionParams(TextDocumentIdentifier("file:///source.dart"), Position(2, 17))
        val future = bridgeServer.getSuper(params)
        val request = requireNotNull(capturedRequests.find { it.get("method")?.asString == "lsp.handle" })
        val message = request.getAsJsonObject("params").getAsJsonObject("lspMessage")
        assertEquals("dart/textDocument/super", message.get("method").asString)
        assertEquals("file:///source.dart", message.getAsJsonObject("params").getAsJsonObject("textDocument").get("uri").asString)
        assertEquals(2, message.getAsJsonObject("params").getAsJsonObject("position").get("line").asInt)
        assertEquals(17, message.getAsJsonObject("params").getAsJsonObject("position").get("character").asInt)
        capturedListener.onResponse("""
            {"id":"123","result":{"lspResponse":{"jsonrpc":"2.0","id":"123","result":
              {"uri":"file:///parent.dart","range":{"start":{"line":1,"character":7},"end":{"line":1,"character":13}}}
            }}}
        """.trimIndent())
        val result = requireNotNull(future.get(5, TimeUnit.SECONDS))
        assertEquals("file:///parent.dart", result.uri)
        assertEquals(Position(1, 7), result.range.start)
        assertEquals(0, legacyHierarchyRequests)
    }

    fun testSuperNullResultDoesNotRequestLegacyHierarchy() {
        val future = bridgeServer.getSuper(org.eclipse.lsp4j.TextDocumentPositionParams(TextDocumentIdentifier("file:///source.dart"), Position(0, 0)))
        capturedListener.onResponse("""
            {"id":"123","result":{"lspResponse":{"jsonrpc":"2.0","id":"123","result":null}}}
        """.trimIndent())
        assertNull(future.get(5, TimeUnit.SECONDS))
        assertEquals(0, legacyHierarchyRequests)
    }

    fun testSuperUnsupportedAndErrorResponsesDoNotRequestLegacyHierarchy() {
        for (code in listOf(-32601, -32603)) {
            val future = bridgeServer.getSuper(org.eclipse.lsp4j.TextDocumentPositionParams(TextDocumentIdentifier("file:///source.dart"), Position(0, 0)))
            val request = capturedRequests.last { it.lspMethod() == "dart/textDocument/super" }
            val requestId = request.get("id").asString
            val lspId = request.getAsJsonObject("params").getAsJsonObject("lspMessage").get("id").asString
            capturedListener.onResponse("""
                {"id":"$requestId","result":{"lspResponse":{"jsonrpc":"2.0","id":"$lspId",
                "error":{"code":$code,"message":"Unavailable"}}}}
            """.trimIndent())
            try {
                future.get(5, TimeUnit.SECONDS)
                fail("The public LSP client must receive the error")
            } catch (e: java.util.concurrent.ExecutionException) {
                assertTrue(e.cause is org.eclipse.lsp4j.jsonrpc.ResponseErrorException)
            }
        }
        assertEquals(0, legacyHierarchyRequests)
    }

    // --- Hierarchy ---

    fun testPrepareTypeHierarchyRequest() {
        val params = TypeHierarchyPrepareParams().apply {
            textDocument = TextDocumentIdentifier("file://test.dart")
            position = Position(1, 2)
        }

        val future = bridgeServer.prepareTypeHierarchy(params)

        val jsonObject = capturedRequests.find { it.get("method")?.asString == "lsp.handle" }
        assertNotNull("An lsp.handle request should be sent to DAS", jsonObject)
        assertEquals("123", jsonObject!!.get("id").asString)

        val lspMessage = jsonObject.getAsJsonObject("params").getAsJsonObject("lspMessage")
        assertEquals("123", lspMessage.get("id").asString)
        assertEquals("textDocument/prepareTypeHierarchy", lspMessage.get("method").asString)

        val responseJson = """
                {
                  "id": "123",
                  "result": {
                    "lspResponse": {
                      "jsonrpc": "2.0",
                      "id": "123",
                      "result": [
                        {
                          "name": "Dog",
                          "kind": 5,
                          "uri": "file://test.dart",
                          "range": {"start": {"line": 1, "character": 0}, "end": {"line": 5, "character": 1}},
                          "selectionRange": {"start": {"line": 1, "character": 6}, "end": {"line": 1, "character": 9}}
                        }
                      ]
                    }
                  }
                }
            """.trimIndent()

        capturedListener.onResponse(responseJson)

        val result = future.get(5, TimeUnit.SECONDS)
        assertNotNull(result)
        assertEquals(1, result.size)
        assertEquals("Dog", result[0].name)
        assertEquals(SymbolKind.Class, result[0].kind)
        assertEquals("file://test.dart", result[0].uri)
    }

    fun testTypeHierarchySupertypesRequest() {
        val item = TypeHierarchyItem(
            "Dog",
            SymbolKind.Class,
            "file://test.dart",
            Range(Position(1, 0), Position(5, 1)),
            Range(Position(1, 6), Position(1, 9))
        )
        val params = TypeHierarchySupertypesParams().apply {
            this.item = item
        }

        val future = bridgeServer.typeHierarchySupertypes(params)

        val jsonObject = capturedRequests.find { it.get("method")?.asString == "lsp.handle" }
        assertNotNull("An lsp.handle request should be sent to DAS", jsonObject)
        assertEquals("123", jsonObject!!.get("id").asString)

        val lspMessage = jsonObject.getAsJsonObject("params").getAsJsonObject("lspMessage")
        assertEquals("123", lspMessage.get("id").asString)
        assertEquals("typeHierarchy/supertypes", lspMessage.get("method").asString)

        val responseJson = """
                {
                  "id": "123",
                  "result": {
                    "lspResponse": {
                      "jsonrpc": "2.0",
                      "id": "123",
                      "result": [
                        {
                          "name": "Animal",
                          "kind": 5,
                          "uri": "file://test.dart",
                          "range": {"start": {"line": 0, "character": 0}, "end": {"line": 0, "character": 24}},
                          "selectionRange": {"start": {"line": 0, "character": 15}, "end": {"line": 0, "character": 21}}
                        }
                      ]
                    }
                  }
                }
            """.trimIndent()

        capturedListener.onResponse(responseJson)

        val result = future.get(5, TimeUnit.SECONDS)
        assertNotNull(result)
        assertEquals(1, result.size)
        assertEquals("Animal", result[0].name)
    }

    fun testTypeHierarchySubtypesRequest() {
        val item = TypeHierarchyItem(
            "Dog",
            SymbolKind.Class,
            "file://test.dart",
            Range(Position(1, 0), Position(5, 1)),
            Range(Position(1, 6), Position(1, 9))
        )
        val params = TypeHierarchySubtypesParams().apply {
            this.item = item
        }

        val future = bridgeServer.typeHierarchySubtypes(params)

        val jsonObject = capturedRequests.find { it.get("method")?.asString == "lsp.handle" }
        assertNotNull("An lsp.handle request should be sent to DAS", jsonObject)
        assertEquals("123", jsonObject!!.get("id").asString)

        val lspMessage = jsonObject.getAsJsonObject("params").getAsJsonObject("lspMessage")
        assertEquals("123", lspMessage.get("id").asString)
        assertEquals("typeHierarchy/subtypes", lspMessage.get("method").asString)

        val responseJson = """
                {
                  "id": "123",
                  "result": {
                    "lspResponse": {
                      "jsonrpc": "2.0",
                      "id": "123",
                      "result": [
                        {
                          "name": "Labrador",
                          "kind": 5,
                          "uri": "file://test.dart",
                          "range": {"start": {"line": 7, "character": 0}, "end": {"line": 7, "character": 27}},
                          "selectionRange": {"start": {"line": 7, "character": 6}, "end": {"line": 7, "character": 14}}
                        }
                      ]
                    }
                  }
                }
            """.trimIndent()

        capturedListener.onResponse(responseJson)

        val result = future.get(5, TimeUnit.SECONDS)
        assertNotNull(result)
        assertEquals(1, result.size)
        assertEquals("Labrador", result[0].name)
    }

    fun testPrepareCallHierarchyRequest() {
        val params = CallHierarchyPrepareParams().apply {
            textDocument = TextDocumentIdentifier("file://test.dart")
            position = Position(1, 2)
        }

        val future = bridgeServer.prepareCallHierarchy(params)

        val jsonObject = capturedRequests.find { it.get("method")?.asString == "lsp.handle" }
        assertNotNull("An lsp.handle request should be sent to DAS", jsonObject)
        assertEquals("123", jsonObject!!.get("id").asString)

        val lspMessage = jsonObject.getAsJsonObject("params").getAsJsonObject("lspMessage")
        assertEquals("123", lspMessage.get("id").asString)
        assertEquals("textDocument/prepareCallHierarchy", lspMessage.get("method").asString)

        val responseJson = """
                {
                  "id": "123",
                  "result": {
                    "lspResponse": {
                      "jsonrpc": "2.0",
                      "id": "123",
                      "result": [
                        {
                          "name": "bark",
                          "kind": 6,
                          "uri": "file://test.dart",
                          "range": {"start": {"line": 2, "character": 2}, "end": {"line": 4, "character": 3}},
                          "selectionRange": {"start": {"line": 2, "character": 7}, "end": {"line": 2, "character": 11}}
                        }
                      ]
                    }
                  }
                }
            """.trimIndent()

        capturedListener.onResponse(responseJson)

        val result = future.get(5, TimeUnit.SECONDS)
        assertNotNull(result)
        assertEquals(1, result.size)
        assertEquals("bark", result[0].name)
        assertEquals(SymbolKind.Method, result[0].kind)
    }

    fun testCallHierarchyIncomingCallsRequest() {
        val item = CallHierarchyItem().apply {
            name = "bark"
            kind = SymbolKind.Method
            uri = "file://test.dart"
            range = Range(Position(2, 2), Position(4, 3))
            selectionRange = Range(Position(2, 7), Position(2, 11))
        }
        val params = CallHierarchyIncomingCallsParams().apply {
            this.item = item
        }

        val future = bridgeServer.callHierarchyIncomingCalls(params)

        val jsonObject = capturedRequests.find { it.get("method")?.asString == "lsp.handle" }
        assertNotNull("An lsp.handle request should be sent to DAS", jsonObject)
        assertEquals("123", jsonObject!!.get("id").asString)

        val lspMessage = jsonObject.getAsJsonObject("params").getAsJsonObject("lspMessage")
        assertEquals("123", lspMessage.get("id").asString)
        assertEquals("callHierarchy/incomingCalls", lspMessage.get("method").asString)

        val responseJson = """
                {
                  "id": "123",
                  "result": {
                    "lspResponse": {
                      "jsonrpc": "2.0",
                      "id": "123",
                      "result": [
                        {
                          "from": {
                            "name": "speak",
                            "kind": 6,
                            "uri": "file://test.dart",
                            "range": {"start": {"line": 0, "character": 2}, "end": {"line": 1, "character": 3}},
                            "selectionRange": {"start": {"line": 0, "character": 7}, "end": {"line": 0, "character": 12}}
                          },
                          "fromRanges": [
                            {"start": {"line": 1, "character": 4}, "end": {"line": 1, "character": 10}}
                          ]
                        }
                      ]
                    }
                  }
                }
            """.trimIndent()

        capturedListener.onResponse(responseJson)

        val result = future.get(5, TimeUnit.SECONDS)
        assertNotNull(result)
        assertEquals(1, result.size)
        assertEquals("speak", result[0].from.name)
        assertEquals(1, result[0].fromRanges.size)
    }

    fun testCallHierarchyOutgoingCallsRequest() {
        val item = CallHierarchyItem().apply {
            name = "bark"
            kind = SymbolKind.Method
            uri = "file://test.dart"
            range = Range(Position(2, 2), Position(4, 3))
            selectionRange = Range(Position(2, 7), Position(2, 11))
        }
        val params = CallHierarchyOutgoingCallsParams().apply {
            this.item = item
        }

        val future = bridgeServer.callHierarchyOutgoingCalls(params)

        val jsonObject = capturedRequests.find { it.get("method")?.asString == "lsp.handle" }
        assertNotNull("An lsp.handle request should be sent to DAS", jsonObject)
        assertEquals("123", jsonObject!!.get("id").asString)

        val lspMessage = jsonObject.getAsJsonObject("params").getAsJsonObject("lspMessage")
        assertEquals("123", lspMessage.get("id").asString)
        assertEquals("callHierarchy/outgoingCalls", lspMessage.get("method").asString)

        val responseJson = """
                {
                  "id": "123",
                  "result": {
                    "lspResponse": {
                      "jsonrpc": "2.0",
                      "id": "123",
                      "result": [
                        {
                          "to": {
                            "name": "print",
                            "kind": 12,
                            "uri": "file://core.dart",
                            "range": {"start": {"line": 10, "character": 0}, "end": {"line": 12, "character": 1}},
                            "selectionRange": {"start": {"line": 10, "character": 5}, "end": {"line": 10, "character": 10}}
                          },
                          "fromRanges": [
                            {"start": {"line": 3, "character": 4}, "end": {"line": 3, "character": 17}}
                          ]
                        }
                      ]
                    }
                  }
                }
            """.trimIndent()

        capturedListener.onResponse(responseJson)

        val result = future.get(5, TimeUnit.SECONDS)
        assertNotNull(result)
        assertEquals(1, result.size)
        assertEquals("print", result[0].to.name)
        assertEquals(1, result[0].fromRanges.size)
    }

    fun testReferencesRequest() {
        val params = ReferenceParams().apply {
            textDocument = TextDocumentIdentifier("file://test.dart")
            position = Position(1, 2)
            context = ReferenceContext(true)
        }
        val future = bridgeServer.references(params)
        val jsonObject = requireNotNull(capturedRequests.find {
            it.get("method")?.asString == "lsp.handle"
        }) {
            "An lsp.handle request should be sent to DAS"
        }
        assertEquals("123", jsonObject.get("id").asString)

        val lspMessage = jsonObject.getAsJsonObject("params").getAsJsonObject("lspMessage")
        assertEquals("123", lspMessage.get("id").asString)
        assertEquals("textDocument/references", lspMessage.get("method").asString)

        val responseJson = """
            {
              "id": "123",
              "result": {
                "lspResponse": {
                  "jsonrpc": "2.0",
                  "id": "123",
                  "result": [
                    {
                      "uri": "file:///path/to/file.dart",
                      "range": {
                        "start": {"line": 0, "character": 4},
                        "end": {"line": 0, "character": 10}
                      }
                    }
                  ]
                }
              }
            }
        """.trimIndent()

        capturedListener.onResponse(responseJson)
        val result = future.get(5, TimeUnit.SECONDS)
        assertNotNull(result)
        assertEquals(1, result.size)
        assertEquals("file:///path/to/file.dart", result[0].uri)
        assertEquals(0, result[0].range.start.line)
        assertEquals(4, result[0].range.start.character)
        assertEquals(0, result[0].range.end.line)
        assertEquals(10, result[0].range.end.character)
    }

    fun testDocumentSymbolRequest() {
        val params = DocumentSymbolParams(TextDocumentIdentifier("file:///test.dart"))
        val future = bridgeServer.documentSymbol(params)

        val jsonObject = capturedRequests.find { it.get("method")?.asString == "lsp.handle" }
        assertNotNull("An lsp.handle request should be sent to DAS", jsonObject)

        val lspMessage = jsonObject!!.getAsJsonObject("params").getAsJsonObject("lspMessage")
        assertEquals("textDocument/documentSymbol", lspMessage.get("method").asString)

        val responseJson = """
                {
                  "id": "123",
                  "result": {
                    "lspResponse": {
                      "jsonrpc": "2.0",
                      "id": "123",
                      "result": [
                        {
                          "name": "MyClass",
                          "kind": 5,
                          "range": {
                            "start": { "line": 0, "character": 0 },
                            "end": { "line": 4, "character": 1 }
                          },
                          "selectionRange": {
                            "start": { "line": 0, "character": 6 },
                            "end": { "line": 0, "character": 13 }
                          },
                          "children": [
                            {
                              "name": "myMethod",
                              "detail": "(String name)",
                              "kind": 6,
                              "range": {
                                "start": { "line": 1, "character": 2 },
                                "end": { "line": 3, "character": 3 }
                              },
                              "selectionRange": {
                                "start": { "line": 1, "character": 7 },
                                "end": { "line": 1, "character": 15 }
                              }
                            }
                          ]
                        }
                      ]
                    }
                  }
                }
            """.trimIndent()

        capturedListener.onResponse(responseJson)

        val result = future.get(5, TimeUnit.SECONDS)
        assertNotNull(result)
        assertEquals(1, result.size)
        val rootSymbol = result[0].right
        assertEquals("MyClass", rootSymbol.name)
        assertEquals(SymbolKind.Class, rootSymbol.kind)
        assertEquals(1, rootSymbol.children.size)
        assertEquals("myMethod", rootSymbol.children[0].name)
        assertEquals("(String name)", rootSymbol.children[0].detail)
    }

    fun testIsDartSdkVersionSufficientForLspReferences() {
        assertTrue(DartAnalysisServerService.isDartSdkVersionSufficientForLspReferences("3.14.0-65.0.dev"))
        assertTrue(DartAnalysisServerService.isDartSdkVersionSufficientForLspReferences("3.15.0"))
        assertTrue(DartAnalysisServerService.isDartSdkVersionSufficientForLspReferences("4.0.0"))

        assertFalse(DartAnalysisServerService.isDartSdkVersionSufficientForLspReferences("3.13.0"))
        assertFalse(DartAnalysisServerService.isDartSdkVersionSufficientForLspReferences("3.0.0"))
        assertFalse(DartAnalysisServerService.isDartSdkVersionSufficientForLspReferences("2.19.0"))
        assertFalse(DartAnalysisServerService.isDartSdkVersionSufficientForLspReferences("2.14.0"))
    }

    fun testInitializeCapabilitiesIncludesFileOperations() {
        val initResult = bridgeServer.initialize(InitializeParams()).get(5, TimeUnit.SECONDS)
        assertNotNull("InitializeResult should not be null", initResult)
        val fileOperations = initResult.capabilities.workspace?.fileOperations
        assertNotNull("Workspace fileOperations should be advertised", fileOperations)
        val willRename = checkNotNull(fileOperations?.willRename) {
            "willRename file operations should be advertised"
        }
        val filters = checkNotNull(willRename.filters) {
            "willRename filters should not be null"
        }
        assertEquals(2, filters.size)

        val dartFileFilter = filters[0]
        assertEquals("file", dartFileFilter.scheme)
        assertEquals("**/*.dart", dartFileFilter.pattern?.glob)
        assertEquals(FileOperationPatternKind.File, dartFileFilter.pattern?.matches)

        val folderFilter = filters[1]
        assertEquals("file", folderFilter.scheme)
        assertEquals("**/*", folderFilter.pattern?.glob)
        assertEquals(FileOperationPatternKind.Folder, folderFilter.pattern?.matches)
    }

    fun testWillRenameFilesRequest() {
        val oldUri = "file:///project/lib/old_folder"
        val newUri = "file:///project/lib/new_folder"
        val params = RenameFilesParams(listOf(FileRename(oldUri, newUri)))

        val future = bridgeServer.willRenameFiles(params)

        val jsonObject = requireNotNull(capturedRequests.find { it.get("method")?.asString == "lsp.handle" }) {
            "An lsp.handle request should be sent to DAS"
        }
        assertEquals("123", jsonObject.get("id")?.asString)

        val lspMessage = jsonObject.getAsJsonObject("params").getAsJsonObject("lspMessage")
        assertEquals("123", lspMessage.get("id").asString)
        assertEquals("workspace/willRenameFiles", lspMessage.get("method").asString)

        val lspParams = lspMessage.getAsJsonObject("params")
        val filesArray = lspParams.getAsJsonArray("files")
        assertEquals(1, filesArray.size())
        val fileRenameObj = filesArray.get(0).asJsonObject
        assertEquals(oldUri, fileRenameObj.get("oldUri").asString)
        assertEquals(newUri, fileRenameObj.get("newUri").asString)

        val responseJson = """
            {
              "id": "123",
              "result": {
                "lspResponse": {
                  "jsonrpc": "2.0",
                  "id": "123",
                  "result": {
                    "documentChanges": [
                      {
                        "textDocument": {
                          "uri": "file:///project/lib/main.dart",
                          "version": null
                        },
                        "edits": [
                          {
                            "range": {
                              "start": {"line": 0, "character": 7},
                              "end": {"line": 0, "character": 22}
                            },
                            "newText": "'package:project/new_folder/a.dart'"
                          }
                        ]
                      }
                    ]
                  }
                }
              }
            }
        """.trimIndent()

        capturedListener.onResponse(responseJson)

        val editResult = checkNotNull(future.get(5, TimeUnit.SECONDS)) { "WorkspaceEdit result should not be null" }
        val docChanges = checkNotNull(editResult.documentChanges) { "documentChanges should not be null" }
        assertEquals(1, docChanges.size)
        assertTrue("documentChanges item should be Left (TextDocumentEdit)", docChanges[0].isLeft)
        val textDocEdit = docChanges[0].left
        assertEquals("file:///project/lib/main.dart", textDocEdit.textDocument.uri)
        assertEquals(1, textDocEdit.edits.size)
        assertEquals("'package:project/new_folder/a.dart'", textDocEdit.edits[0].newText)
    }

    fun testBuildLspCapabilitiesIncludesFileOperations() {
        val caps = DartAnalysisServerService.buildLspCapabilities("3.8.0")
        val workspace = caps.getAsJsonObject("workspace")
        assertNotNull("workspace capability should not be null", workspace)
        val fileOperations = workspace.getAsJsonObject("fileOperations")
        assertNotNull("fileOperations capability should not be null", fileOperations)
        assertTrue("willRename should be true", fileOperations.get("willRename").asBoolean)
    }

    fun testIsDartSdkVersionSufficientForLspRename() {
        assertFalse(DartAnalysisServerService.isDartSdkVersionSufficientForLspRename("3.14.0-251.0.dev"))
        assertTrue(DartAnalysisServerService.isDartSdkVersionSufficientForLspRename("3.14.0-252.0.dev"))
        assertTrue(DartAnalysisServerService.isDartSdkVersionSufficientForLspRename("3.14.0"))
        assertFalse(DartAnalysisServerService.isDartSdkVersionSufficientForLspRename("3.13.5"))
    }

    fun testBuildLspCapabilitiesIncludesRenamePrepareSupport() {
        val sufficient = DartAnalysisServerService.buildLspCapabilities("3.14.0-252.0.dev").getAsJsonObject("textDocument")
        val rename = requireNotNull(sufficient.getAsJsonObject("rename")) { "rename capability should be advertised" }
        assertTrue(rename.get("prepareSupport").asBoolean)

        val older = DartAnalysisServerService.buildLspCapabilities("3.14.0-251.0.dev").getAsJsonObject("textDocument")
        assertFalse("rename capability should not be advertised for older SDKs", older.has("rename"))
    }

    fun testInitializeCapabilitiesIncludeRenameProvider() {
        val initResult = bridgeServer.initialize(InitializeParams()).get(5, TimeUnit.SECONDS)
        val renameProvider = requireNotNull(initResult.capabilities.renameProvider) { "renameProvider should be set" }
        assertTrue("renameProvider should carry RenameOptions", renameProvider.isRight)
        assertEquals(true, renameProvider.right.prepareProvider)
    }

    fun testPrepareRenameRequest() {
        val params = PrepareRenameParams(TextDocumentIdentifier("file:///project/lib/a.dart"), Position(6, 9))

        val future = bridgeServer.prepareRename(params)

        val lspMessage = requireNotNull(capturedRequests.find { it.get("method")?.asString == "lsp.handle" }) {
            "An lsp.handle request should be sent to DAS"
        }.getAsJsonObject("params").getAsJsonObject("lspMessage")
        assertEquals("textDocument/prepareRename", lspMessage.get("method").asString)
        assertEquals(9, lspMessage.getAsJsonObject("params").getAsJsonObject("position").get("character").asInt)

        capturedListener.onResponse(
            """
            {"id": "123", "result": {"lspResponse": {"jsonrpc": "2.0", "id": "123", "result": {
              "range": {"start": {"line": 6, "character": 9}, "end": {"line": 6, "character": 14}},
              "placeholder": "greet"
            }}}}
            """.trimIndent()
        )

        val result = requireNotNull(future.get(5, TimeUnit.SECONDS)) { "prepareRename result should not be null" }
        assertTrue("The result should be a PrepareRenameResult", result.isSecond)
        assertEquals("greet", result.second.placeholder)
        assertEquals(Range(Position(6, 9), Position(6, 14)), result.second.range)
    }

    fun testRenameRequest() {
        val params = RenameParams(TextDocumentIdentifier("file:///project/lib/a.dart"), Position(6, 9), "welcome")

        val future = bridgeServer.rename(params)

        val lspMessage = requireNotNull(capturedRequests.find { it.get("method")?.asString == "lsp.handle" }) {
            "An lsp.handle request should be sent to DAS"
        }.getAsJsonObject("params").getAsJsonObject("lspMessage")
        assertEquals("textDocument/rename", lspMessage.get("method").asString)
        assertEquals("welcome", lspMessage.getAsJsonObject("params").get("newName").asString)

        capturedListener.onResponse(
            """
            {"id": "123", "result": {"lspResponse": {"jsonrpc": "2.0", "id": "123", "result": {"documentChanges": [
              {"textDocument": {"uri": "file:///project/lib/a.dart", "version": null},
               "edits": [{"range": {"start": {"line": 6, "character": 9}, "end": {"line": 6, "character": 14}},
                          "newText": "welcome"}]}
            ]}}}}
            """.trimIndent()
        )

        val edit = requireNotNull(future.get(5, TimeUnit.SECONDS)) { "rename result should not be null" }
        assertEquals(1, requireNotNull(edit.documentChanges).size)
    }

    fun testRenameErrorResponse() {
        val params = RenameParams(TextDocumentIdentifier("file:///project/lib/a.dart"), Position(0, 0), "x")

        val future = bridgeServer.rename(params)

        capturedListener.onResponse(
            """
            {"id": "123", "result": {"lspResponse": {"jsonrpc": "2.0", "id": "123", "error": {
              "code": -32010, "message": "The function 'print' is defined in the SDK, so cannot be renamed."
            }}}}
            """.trimIndent()
        )

        try {
            future.get(5, TimeUnit.SECONDS)
            fail("The rename future should complete exceptionally")
        }
        catch (e: ExecutionException) {
            val cause = e.cause as? ResponseErrorException
            assertNotNull("The cause should be a ResponseErrorException", cause)
            assertEquals("The function 'print' is defined in the SDK, so cannot be renamed.", cause?.responseError?.message)
        }
    }

    fun testLauncherCreationSucceedsWithoutDuplicateRpcMethodException() {
        val launcher = Launcher.createLauncher(
            bridgeServer,
            LanguageClient::class.java,
            ByteArrayInputStream(ByteArray(0)),
            ByteArrayOutputStream()
        )
        assertNotNull("Launcher should be created successfully without Duplicate RPC method exceptions", launcher)
    }

    fun testWorkspaceApplyEditRequestForwardedAndResponseSentBack() {
        val serverRequestJson = """
            {
              "id": "das_req_1",
              "method": "lsp.handle",
              "params": {
                "lspMessage": {
                  "jsonrpc": "2.0",
                  "id": 99,
                  "method": "workspace/applyEdit",
                  "params": {
                    "label": "Sort Members",
                    "edit": {
                      "changes": {
                        "file:///test.dart": [
                          {
                            "range": {
                              "start": { "line": 0, "character": 0 },
                              "end": { "line": 1, "character": 0 }
                            },
                            "newText": "// sorted\n"
                          }
                        ]
                      }
                    }
                  }
                }
              }
            }
        """.trimIndent()

        capturedListener.onResponse(serverRequestJson)

        // Verify client received the applyEdit call
        assertNotNull("Client should have received applyEdit params", mockClient.lastApplyWorkspaceEditParams)
        assertEquals("Sort Members", mockClient.lastApplyWorkspaceEditParams?.label)

        // Verify response was sent back to DAS
        val responseJsonObject = capturedResponses.find { it.get("id")?.asString == "das_req_1" }
        assertNotNull("A response should be sent back to DAS with id das_req_1", responseJsonObject)

        val lspResponse = responseJsonObject!!.getAsJsonObject("result")?.getAsJsonObject("lspResponse")
        assertNotNull("response should contain lspResponse", lspResponse)
        assertEquals(99, lspResponse!!.get("id").asInt)
        assertNotNull("lspMessage should contain result", lspResponse.getAsJsonObject("result"))
        assertEquals(true, lspResponse.getAsJsonObject("result").get("applied").asBoolean)
    }

    fun testWorkspaceConfigurationRequestForwardedAndResponseSentBack() {
        val dartConfig = JsonObject().apply {
            add(DartLspInlayHintsConfiguration.INLAY_HINTS_KEY, JsonObject())
        }
        mockClient.configurationResult = listOf(dartConfig, null)

        val serverRequestJson = """
            {
              "id": "das_cfg_1",
              "method": "lsp.handle",
              "params": {
                "lspMessage": {
                  "jsonrpc": "2.0",
                  "id": 7,
                  "method": "workspace/configuration",
                  "params": {
                    "items": [
                      { "section": "dart" },
                      { "section": "flutter" }
                    ]
                  }
                }
              }
            }
        """.trimIndent()

        capturedListener.onResponse(serverRequestJson)

        val receivedParams = requireNotNull(mockClient.lastConfigurationParams) {
            "Client should have received configuration params"
        }
        assertEquals(2, receivedParams.items.size)
        assertEquals("dart", receivedParams.items[0].section)
        assertEquals("flutter", receivedParams.items[1].section)

        val responseJsonObject = requireNotNull(capturedResponses.find { it.get("id")?.asString == "das_cfg_1" }) {
            "A response should be sent back to DAS with id das_cfg_1"
        }
        val lspResponse = requireNotNull(responseJsonObject.getAsJsonObject("result")?.getAsJsonObject("lspResponse")) {
            "response should contain lspResponse"
        }
        assertEquals(7, lspResponse.get("id").asInt)
        val resultArray = requireNotNull(lspResponse.getAsJsonArray("result")) {
            "lspResponse should contain a result array"
        }
        assertEquals(2, resultArray.size())
        assertEquals(dartConfig, resultArray[0].asJsonObject)
        assertTrue(resultArray[1].isJsonNull)
    }

    fun testWorkspaceConfigurationAnsweredWithNullsWhenNoClientConnected() {
        bridgeServer.stop()
        val unconnectedBridge = DartBridgeLspServer(project)
        try {
            val serverRequestJson = """
                {
                  "id": "das_cfg_no_client",
                  "method": "lsp.handle",
                  "params": {
                    "lspMessage": {
                      "jsonrpc": "2.0",
                      "id": 8,
                      "method": "workspace/configuration",
                      "params": {
                        "items": [
                          { "section": "dart" },
                          { "section": "flutter" }
                        ]
                      }
                    }
                  }
                }
            """.trimIndent()

            capturedListener.onResponse(serverRequestJson)

            val responseJsonObject = requireNotNull(capturedResponses.find { it.get("id")?.asString == "das_cfg_no_client" }) {
                "A response should be sent back to DAS even when no client is connected"
            }
            val lspResponse = requireNotNull(responseJsonObject.getAsJsonObject("result")?.getAsJsonObject("lspResponse"))
            assertEquals(8, lspResponse.get("id").asInt)
            val resultArray = requireNotNull(lspResponse.getAsJsonArray("result"))
            assertEquals(2, resultArray.size())
            assertTrue(resultArray[0].isJsonNull)
            assertTrue(resultArray[1].isJsonNull)
        } finally {
            unconnectedBridge.stop()
        }
    }

    fun testWorkspaceConfigurationAnsweredWithNullsWhenParamsMalformed() {
        val serverRequestJson = """
            {
              "id": "das_cfg_malformed",
              "method": "lsp.handle",
              "params": {
                "lspMessage": {
                  "jsonrpc": "2.0",
                  "id": 9,
                  "method": "workspace/configuration",
                  "params": {
                    "items": [
                      "not_an_object",
                      123
                    ]
                  }
                }
              }
            }
        """.trimIndent()

        capturedListener.onResponse(serverRequestJson)

        val responseJsonObject = requireNotNull(capturedResponses.find { it.get("id")?.asString == "das_cfg_malformed" }) {
            "A response should be sent back to DAS even when params fail to parse"
        }
        val lspResponse = requireNotNull(responseJsonObject.getAsJsonObject("result")?.getAsJsonObject("lspResponse"))
        assertEquals(9, lspResponse.get("id").asInt)
        val resultArray = requireNotNull(lspResponse.getAsJsonArray("result"))
        assertEquals(2, resultArray.size())
        assertTrue(resultArray[0].isJsonNull)
        assertTrue(resultArray[1].isJsonNull)
    }

    fun testStopWithdrawsWorkspaceConfigurationCapability() {
        capturedRequests.clear()
        bridgeServer.initialize(InitializeParams()).get(5, TimeUnit.SECONDS)

        val initCapReq = requireNotNull(capturedRequests.lastOrNull { it.get("method")?.asString == "server.setClientCapabilities" }) {
            "initialize() should send server.setClientCapabilities"
        }
        val initWorkspaceCap = initCapReq.getAsJsonObject("params")
            .getAsJsonObject("lspCapabilities")
            .getAsJsonObject("workspace")
        assertTrue(initWorkspaceCap.get("configuration").asBoolean)

        capturedRequests.clear()
        bridgeServer.stop()
        assertFalse("isClientConnected should be false after stop()", bridgeServer.isClientConnected)

        val stopCapReq = requireNotNull(capturedRequests.lastOrNull { it.get("method")?.asString == "server.setClientCapabilities" }) {
            "stop() should withdraw workspace.configuration via server.setClientCapabilities"
        }
        val stopWorkspaceCap = stopCapReq.getAsJsonObject("params")
            .getAsJsonObject("lspCapabilities")
            .getAsJsonObject("workspace")
        assertFalse(stopWorkspaceCap?.has("configuration") == true)
    }

    fun testDescriptorClientCapabilitiesAndInitializationOptions() {
        val descriptor = DartLspServerDescriptor(project)
        val wasEnabled = DartConfigurable.isExperimentalLspFeaturesEnabled(project)

        try {
            // workspace.fileOperations.willRename is not gated on experimental LSP features.
            DartConfigurable.setExperimentalLspFeaturesEnabled(project, false)
            val capabilities = descriptor.clientCapabilities

            assertEquals(true, capabilities.workspace?.fileOperations?.willRename)
            assertEquals(true, capabilities.workspace?.fileOperations?.dynamicRegistration)
            assertEquals(true, capabilities.textDocument?.publishDiagnostics?.relatedInformation)
            assertEquals(true, capabilities.textDocument?.publishDiagnostics?.codeDescriptionSupport)

            val experimental = checkNotNull(capabilities.experimental as? Map<*, *>) {
                "experimental capabilities should be a Map"
            }
            assertTrue("experimental capabilities should include closingLabels", experimental.containsKey("closingLabels"))

            val initOptions = checkNotNull(descriptor.createInitializationOptions() as? Map<*, *>) {
                "initializationOptions should be a Map"
            }
            assertEquals(true, initOptions["closingLabels"])
        } finally {
            DartConfigurable.setExperimentalLspFeaturesEnabled(project, wasEnabled)
        }
    }

    fun testDescriptorGetWorkspaceConfiguration() {
        val descriptor = DartLspServerDescriptor(project)

        val dartItem = ConfigurationItem().apply { section = "dart" }
        val dartConfig = descriptor.getWorkspaceConfiguration(dartItem) as? JsonObject
        assertNotNull("dart section should return a JsonObject", dartConfig)
        assertNotNull(
            "dart section should contain inlayHints",
            dartConfig!!.getAsJsonObject(DartLspInlayHintsConfiguration.INLAY_HINTS_KEY)
        )

        val unknownItem = ConfigurationItem().apply { section = "flutter" }
        assertNull("unknown section should return null", descriptor.getWorkspaceConfiguration(unknownItem))
    }

    fun testForwardRequestUpdatesFilesContentFromBackgroundThread() {
        val das = DartAnalysisServerService.getInstance(project)
        val changedDocsField = DartAnalysisServerService::class.java.getDeclaredField("myChangedDocuments").apply {
            isAccessible = true
        }
        @Suppress("UNCHECKED_CAST")
        val changedDocs = changedDocsField.get(das) as MutableSet<Document>
        val dummyDoc = EditorFactory.getInstance().createDocument("void main() {}")
        changedDocs.add(dummyDoc)

        val bgTask = ApplicationManager.getApplication().executeOnPooledThread {
            assertFalse(
                "Background thread should not start with read access",
                ApplicationManager.getApplication().isReadAccessAllowed
            )
            val params = HoverParams(TextDocumentIdentifier("file:///test.dart"), Position(1, 2))
            bridgeServer.hover(params)
        }
        bgTask.get(5, TimeUnit.SECONDS)

        assertTrue(
            "updateFilesContent() should have been called and cleared myChangedDocuments",
            changedDocs.isEmpty()
        )
        assertEquals(1, capturedRequests.size)
    }

    fun testForwardRequestDoesNotDeadlockDuringWriteAction() {
        WriteAction.run<Throwable> {
            val bgTask = ApplicationManager.getApplication().executeOnPooledThread {
                val params = RenameFilesParams(listOf(FileRename("file:///old.dart", "file:///new.dart")))
                bridgeServer.willRenameFiles(params)
            }
            // Should complete without deadlocking even while EDT holds the write lock
            bgTask.get(5, TimeUnit.SECONDS)
        }
        assertEquals(1, capturedRequests.size)
    }

    fun testIsDartSdkVersionSufficientForLspHighlighting() {
        assertTrue(DartAnalysisServerService.isDartSdkVersionSufficientForLspHighlighting("3.15.0-67.0.dev"))
        assertTrue(DartAnalysisServerService.isDartSdkVersionSufficientForLspHighlighting("3.15.0-68.0.dev"))
        assertTrue(DartAnalysisServerService.isDartSdkVersionSufficientForLspHighlighting("3.15.0"))
        assertTrue(DartAnalysisServerService.isDartSdkVersionSufficientForLspHighlighting("4.0.0"))

        assertFalse(DartAnalysisServerService.isDartSdkVersionSufficientForLspHighlighting("3.15.0-66.0.dev"))
        assertFalse(DartAnalysisServerService.isDartSdkVersionSufficientForLspHighlighting("3.14.0-307.0.dev"))
        assertFalse(DartAnalysisServerService.isDartSdkVersionSufficientForLspHighlighting("3.14.0-217.0.dev"))
        assertFalse(DartAnalysisServerService.isDartSdkVersionSufficientForLspHighlighting("3.14.0-65.0.dev"))
        assertFalse(DartAnalysisServerService.isDartSdkVersionSufficientForLspHighlighting("3.13.0"))
        assertFalse(DartAnalysisServerService.isDartSdkVersionSufficientForLspHighlighting("3.0.0"))
        assertFalse(DartAnalysisServerService.isDartSdkVersionSufficientForLspHighlighting("2.19.0"))
        assertFalse(DartAnalysisServerService.isDartSdkVersionSufficientForLspHighlighting("2.14.0"))
    }

    fun testIsDartSdkVersionSufficientForLspReanalyze() {
        assertTrue(DartAnalysisServerService.isDartSdkVersionSufficientForLspReanalyze("3.14.0-252.0.dev"))
        assertTrue(DartAnalysisServerService.isDartSdkVersionSufficientForLspReanalyze("3.14.0-253.0.dev"))
        assertTrue(DartAnalysisServerService.isDartSdkVersionSufficientForLspReanalyze("3.14.0"))
        assertTrue(DartAnalysisServerService.isDartSdkVersionSufficientForLspReanalyze("3.15.0"))
        assertTrue(DartAnalysisServerService.isDartSdkVersionSufficientForLspReanalyze("4.0.0"))

        assertFalse(DartAnalysisServerService.isDartSdkVersionSufficientForLspReanalyze("3.14.0-251.0.dev"))
        assertFalse(DartAnalysisServerService.isDartSdkVersionSufficientForLspReanalyze("3.14.0-65.0.dev"))
        assertFalse(DartAnalysisServerService.isDartSdkVersionSufficientForLspReanalyze("3.13.0"))
        assertFalse(DartAnalysisServerService.isDartSdkVersionSufficientForLspReanalyze("3.0.0"))
        assertFalse(DartAnalysisServerService.isDartSdkVersionSufficientForLspReanalyze("2.19.0"))
    }

    fun testIsLspHighlightingEnabled() {
        val previousExperimental = DartConfigurable.isExperimentalLspFeaturesEnabled(project)
        try {
            DartConfigurable.setExperimentalLspFeaturesEnabled(project, true)
            withPinnedSdkVersion("3.15.0") {
                assertTrue("Expected highlighting enabled on SDK 3.15.0", DartAnalysisServerService.isLspHighlightingEnabled(project))
            }
            withPinnedSdkVersion("3.13.0") {
                assertFalse("Expected highlighting disabled on SDK 3.13.0", DartAnalysisServerService.isLspHighlightingEnabled(project))
            }

            DartConfigurable.setExperimentalLspFeaturesEnabled(project, false)
            withPinnedSdkVersion("3.15.0") {
                assertFalse(
                    "Expected highlighting disabled when experimental setting is false",
                    DartAnalysisServerService.isLspHighlightingEnabled(project),
                )
            }
        } finally {
            DartConfigurable.setExperimentalLspFeaturesEnabled(project, previousExperimental)
        }
    }

    fun testIsLspHighlightingActive() {
        val previousExperimental = DartConfigurable.isExperimentalLspFeaturesEnabled(project)
        val das = DartAnalysisServerService.getInstance(project)
        try {
            DartConfigurable.setExperimentalLspFeaturesEnabled(project, true)

            withPinnedSdkVersion("3.15.0") {
                // Before semantic tokens advertisement: inactive even with sufficient SDK and flag on.
                assertFalse(das.isSemanticTokensAdvertised)
                assertFalse(DartAnalysisServerService.isLspHighlightingActive(project))

                // After advertisement with sufficient SDK and experimental flag on: active.
                das.setSemanticTokensAdvertised(true)
                assertTrue(DartAnalysisServerService.isLspHighlightingActive(project))

                // Experimental flag off: inactive even when advertised on sufficient SDK.
                DartConfigurable.setExperimentalLspFeaturesEnabled(project, false)
                assertFalse(DartAnalysisServerService.isLspHighlightingActive(project))
                DartConfigurable.setExperimentalLspFeaturesEnabled(project, true)
                assertTrue(DartAnalysisServerService.isLspHighlightingActive(project))
            }

            // Exact minimum SDK boundary vs. one dev version below minimum while still advertised:
            withPinnedSdkVersion("3.15.0-67.0.dev") {
                assertTrue(DartAnalysisServerService.isLspHighlightingActive(project))
            }
            withPinnedSdkVersion("3.15.0-66.0.dev") {
                assertFalse(DartAnalysisServerService.isLspHighlightingActive(project))
            }

            // Resetting advertisement on sufficient SDK deactivates highlighting:
            withPinnedSdkVersion("3.15.0") {
                das.setSemanticTokensAdvertised(false)
                assertFalse(DartAnalysisServerService.isLspHighlightingActive(project))
            }
        } finally {
            DartConfigurable.setExperimentalLspFeaturesEnabled(project, previousExperimental)
            das.setSemanticTokensAdvertised(false)
        }
    }

    fun testAnalysisSetSubscriptions_omitsHighlightsOnlyWhenLspHighlightingActive() {
        val previousExperimental = DartConfigurable.isExperimentalLspFeaturesEnabled(project)
        val das = DartAnalysisServerService.getInstance(project)
        val expectedAlwaysSubscribed = listOf(
            AnalysisService.OVERRIDES,
            AnalysisService.OUTLINE,
            AnalysisService.IMPLEMENTED,
            AnalysisService.CLOSING_LABELS,
        )

        fun lastSubscriptionsObject(): JsonObject {
            val req = requireNotNull(
                capturedRequests.lastOrNull { it.get("method")?.asString == "analysis.setSubscriptions" },
            ) { "Expected an analysis.setSubscriptions request to be sent to DAS" }
            return req.getAsJsonObject("params").getAsJsonObject("subscriptions")
        }

        try {
            DartConfigurable.setExperimentalLspFeaturesEnabled(project, true)

            withPinnedSdkVersion("3.15.0") {
                // 1. Before semantic tokens are advertised (inactive): HIGHLIGHTS must be included.
                assertFalse(DartAnalysisServerService.isLspHighlightingActive(project))
                capturedRequests.clear()
                das.updateSubscriptions()
                val inactiveSubs = lastSubscriptionsObject()
                assertTrue("HIGHLIGHTS should be subscribed when LSP highlighting is inactive", inactiveSubs.has(AnalysisService.HIGHLIGHTS))
                for (service in expectedAlwaysSubscribed) {
                    assertTrue("$service should remain subscribed", inactiveSubs.has(service))
                }

                // 2. Initialize bridge with a valid legend on SDK 3.15.0 (uses real isLspHighlightingEnabled):
                //    setSemanticTokensAdvertised(true) automatically re-syncs subscriptions without HIGHLIGHTS.
                das.semanticTokensLegend = SemanticTokensLegend(listOf("class", "method"), listOf("declaration"))
                capturedRequests.clear()
                bridgeServer.initialize(InitializeParams()).get(5, TimeUnit.SECONDS)
                assertTrue(DartAnalysisServerService.isLspHighlightingActive(project))
                val activeSubs = lastSubscriptionsObject()
                assertFalse("HIGHLIGHTS must be omitted when LSP highlighting is active", activeSubs.has(AnalysisService.HIGHLIGHTS))
                for (service in expectedAlwaysSubscribed) {
                    assertTrue("$service should remain subscribed while LSP highlighting is active", activeSubs.has(service))
                }

                // 3. Disabling experimental LSP re-includes HIGHLIGHTS on updateSubscriptions().
                DartConfigurable.setExperimentalLspFeaturesEnabled(project, false)
                assertFalse(DartAnalysisServerService.isLspHighlightingActive(project))
                capturedRequests.clear()
                das.updateSubscriptions()
                val disabledSubs = lastSubscriptionsObject()
                assertTrue(
                    "HIGHLIGHTS should be restored when experimental LSP is disabled",
                    disabledSubs.has(AnalysisService.HIGHLIGHTS),
                )

                // 4. Re-enabling experimental LSP and stopping the bridge automatically restores HIGHLIGHTS.
                DartConfigurable.setExperimentalLspFeaturesEnabled(project, true)
                assertTrue(DartAnalysisServerService.isLspHighlightingActive(project))
                capturedRequests.clear()
                bridgeServer.stop()
                assertFalse(DartAnalysisServerService.isLspHighlightingActive(project))
                val stoppedSubs = lastSubscriptionsObject()
                assertTrue(
                    "HIGHLIGHTS should be restored automatically when bridgeServer.stop() clears advertisement",
                    stoppedSubs.has(AnalysisService.HIGHLIGHTS),
                )
            }

            // 5. Insufficient SDK version still includes HIGHLIGHTS even if advertised is toggled true.
            withPinnedSdkVersion("3.15.0-66.0.dev") {
                capturedRequests.clear()
                das.setSemanticTokensAdvertised(true)
                assertFalse(DartAnalysisServerService.isLspHighlightingActive(project))
                val oldSdkSubs = lastSubscriptionsObject()
                assertTrue(
                    "HIGHLIGHTS should stay subscribed when SDK version is below minimum",
                    oldSdkSubs.has(AnalysisService.HIGHLIGHTS),
                )
            }
        } finally {
            DartConfigurable.setExperimentalLspFeaturesEnabled(project, previousExperimental)
            das.setSemanticTokensAdvertised(false)
        }
    }

    fun testSemanticTokensLegendFuture_notMutatedOnTimeout() {
        val das = DartAnalysisServerService.getInstance(project)
        val legendFuture = das.semanticTokensLegendFuture
        assertFalse(legendFuture.isDone)

        // Simulating the timeout pattern used in DartBridgeLspServer.initialize:
        val timedOutCopy = legendFuture.copy().completeOnTimeout(null, 50, TimeUnit.MILLISECONDS)
        val copyResult = timedOutCopy.get(1, TimeUnit.SECONDS)
        assertNull("Copy should have completed with null on timeout", copyResult)

        // The original shared future in DAS must NOT be completed:
        assertFalse("Original future in DAS must remain uncompleted after copy timeout", legendFuture.isDone)

        // Now verify real DAS response can still complete the original future:
        val legend = SemanticTokensLegend(listOf("class"), listOf("declaration"))
        assertTrue("Original future should accept completion", legendFuture.complete(legend))
        assertEquals(legend, das.semanticTokensLegendFuture.get())
    }

    fun testInitializeCapabilitiesIncludesSignatureHelpOptions() {
        val initResult = bridgeServer.initialize(InitializeParams()).get(5, TimeUnit.SECONDS)
        val signatureHelpOptions = initResult.capabilities.signatureHelpProvider
        assertNotNull("signatureHelpProvider capability must be set", signatureHelpOptions)
        assertEquals(listOf("(", ","), signatureHelpOptions.triggerCharacters)
        assertEquals(listOf(","), signatureHelpOptions.retriggerCharacters)
    }

    fun testSignatureHelpRequest() {
        val params = SignatureHelpParams(TextDocumentIdentifier("file:///test.dart"), Position(1, 10))
        val future = bridgeServer.signatureHelp(params)

        val jsonObject = requireNotNull(capturedRequests.find { it.get("method")?.asString == "lsp.handle" }) {
            "An lsp.handle request should be sent to DAS"
        }
        assertEquals("123", jsonObject.get("id")?.asString)

        val lspMessage = jsonObject.getAsJsonObject("params").getAsJsonObject("lspMessage")
        assertEquals("textDocument/signatureHelp", lspMessage.get("method").asString)

        val responseJson = """
            {
              "id": "123",
              "result": {
                "lspResponse": {
                  "jsonrpc": "2.0",
                  "id": "123",
                  "result": {
                    "signatures": [
                      {
                        "label": "someFn(int a, String b)",
                        "parameters": [
                          { "label": "int a" },
                          { "label": "String b" }
                        ]
                      }
                    ],
                    "activeSignature": 0,
                    "activeParameter": 1
                  }
                }
              }
            }
        """.trimIndent()

        capturedListener.onResponse(responseJson)

        val result = future.get(5, TimeUnit.SECONDS)
        assertNotNull(result)
        assertEquals(1, result.signatures.size)
        assertEquals("someFn(int a, String b)", result.signatures[0].label)
        assertEquals(2, result.signatures[0].parameters.size)
        assertEquals("int a", result.signatures[0].parameters[0].label.left)
        assertEquals("String b", result.signatures[0].parameters[1].label.left)
        assertEquals(0, result.activeSignature)
        assertEquals(1, result.activeParameter)
    }

    fun testSignatureHelpRequestWithNullResult() {
        val params = SignatureHelpParams(TextDocumentIdentifier("file:///test.dart"), Position(0, 0))
        val future = bridgeServer.signatureHelp(params)

        val jsonObject = requireNotNull(capturedRequests.find { it.get("method")?.asString == "lsp.handle" }) {
            "An lsp.handle request should be sent to DAS"
        }
        assertEquals("123", jsonObject.get("id")?.asString)

        val responseJson = """
            {
              "id": "123",
              "result": {
                "lspResponse": {
                  "jsonrpc": "2.0",
                  "id": "123",
                  "result": null
                }
              }
            }
        """.trimIndent()

        capturedListener.onResponse(responseJson)

        val result = future.get(5, TimeUnit.SECONDS)
        assertNull(result)
    }

    fun testDescriptorSignatureHelpCustomizerAlwaysEnabled() {
        val properties = PropertiesComponent.getInstance(project)
        val descriptor = DartLspServerDescriptor(project)
        try {
            properties.setValue("dart.lsp.experimental.enabled", true, true)
            assertTrue(descriptor.lspCustomization.signatureHelpCustomizer is LspSignatureHelpSupport)

            properties.setValue("dart.lsp.experimental.enabled", false, true)
            assertTrue(descriptor.lspCustomization.signatureHelpCustomizer is LspSignatureHelpSupport)
        } finally {
            properties.unsetValue("dart.lsp.experimental.enabled")
        }
    }

    fun testParameterInfoHandlerResolvesToLsp() {
        assertEmpty(
            "Legacy Dart-specific parameterInfo handler should no longer be registered",
            LanguageParameterInfo.INSTANCE.allForLanguage(DartLanguage.INSTANCE)
        )
        val handlerClassNames = LanguageParameterInfo.INSTANCE.allForLanguageOrAny(DartLanguage.INSTANCE)
            .map { it.javaClass.name }
        assertTrue(
            "Expected LspParameterInfoHandler for Dart, got: $handlerClassNames",
            handlerClassNames.contains("com.intellij.platform.dartlsp.impl.features.parameterInfo.LspParameterInfoHandler")
        )
    }

    fun testDescriptorCallHierarchyCustomizerAlwaysEnabled() {
        val properties = PropertiesComponent.getInstance(project)
        val descriptor = DartLspServerDescriptor(project)
        try {
            properties.setValue("dart.lsp.experimental.enabled", true, true)
            assertTrue(descriptor.lspCustomization.callHierarchyCustomizer is LspCallHierarchySupport)

            properties.setValue("dart.lsp.experimental.enabled", false, true)
            assertTrue(descriptor.lspCustomization.callHierarchyCustomizer is LspCallHierarchySupport)
        } finally {
            properties.unsetValue("dart.lsp.experimental.enabled")
        }
    }

    fun testCallHierarchyProviderResolvesToLsp() {
        assertEmpty(
            "Legacy Dart-specific callHierarchyProvider should no longer be registered",
            LanguageCallHierarchy.INSTANCE.allForLanguage(DartLanguage.INSTANCE)
        )
        val providerClassNames = LanguageCallHierarchy.INSTANCE.allForLanguageOrAny(DartLanguage.INSTANCE)
            .map { it.javaClass.name }
        assertTrue(
            "Expected LspCallHierarchyProvider for Dart, got: $providerClassNames",
            providerClassNames.contains("com.intellij.platform.dartlsp.impl.features.hierarchy.call.LspCallHierarchyProvider")
        )
	}

    fun testStopIsIdempotentAndDoesNotResetSubsequentDasState() {
        val das = DartAnalysisServerService.getInstance(project)
        try {
            bridgeServer.isLspHighlightingEnabled = { false }
            bridgeServer.initialize(InitializeParams()).get(5, TimeUnit.SECONDS)

            bridgeServer.stop()
            assertTrue(bridgeServer.isStopped)

            // Simulate a newly started bridge advertising semantic tokens on DAS.
            das.setSemanticTokensAdvertised(true)
            capturedRequests.clear()

            // A late shutdown() on the already-stopped bridge must be a no-op on DAS state.
            assertNull(bridgeServer.shutdown().get(5, TimeUnit.SECONDS))
            assertTrue(das.isSemanticTokensAdvertised)
            assertTrue(capturedRequests.none { it.get("method")?.asString == "server.setClientCapabilities" })
        } finally {
            das.setSemanticTokensAdvertised(false)
        }
    }

    fun testStoppedBridgeRejectsRequestsAndNotifications() {
        bridgeServer.stop()
        capturedRequests.clear()
        capturedNotifications.clear()

        assertFailsWithRequestCancelled(bridgeServer.hover(HoverParams(TextDocumentIdentifier("file:///test.dart"), Position(0, 0))))
        assertFailsWithRequestCancelled(bridgeServer.initialize(InitializeParams()))
        assertFalse(bridgeServer.forwardNotification("workspace/didChangeConfiguration", DidChangeConfigurationParams(emptyMap<String, Any>())))
        assertEmpty(capturedRequests)
        assertEmpty(capturedNotifications)
    }

    fun testStopBridgeServerDrainsClientHandshakeWithoutSevereSocketClosedError() {
        val hoverForwarded = CompletableFuture<JsonObject>()
        var hoverClientFuture: CompletableFuture<*>? = null
        requestObserver = { req ->
            if (req.lspMethod() == "textDocument/hover") {
                hoverForwarded.complete(req)
            }
        }
        try {
            // Use a generous timeout so socket closure can only come from the client's disconnect.
            withConnectedBridgeClient(gracefulCloseTimeoutMs = 30_000L) { ctx ->
                hoverClientFuture = ctx.clientLauncher.remoteProxy.textDocumentService.hover(
                    HoverParams(TextDocumentIdentifier("file:///source.dart"), Position(0, 0))
                )
                hoverForwarded.get(5, TimeUnit.SECONDS)

                ctx.manager.stopBridgeServer()
                assertFalse("Server-side socket should remain open for handshake", ctx.serverSideSocket.isClosed)

                val shutdownFuture = ctx.executor.submit<Any?> {
                    val result = ctx.clientLauncher.remoteProxy.shutdown().get(5, TimeUnit.SECONDS)
                    ctx.clientLauncher.remoteProxy.exit()
                    ctx.clientSocket.close()
                    result
                }
                assertNull(shutdownFuture.get(5, TimeUnit.SECONDS))
                waitUntil("Server-side socket should close after client disconnects") { ctx.serverSideSocket.isClosed }
                assertEmpty(ctx.severeRecords)
            }
        } finally {
            hoverClientFuture?.completeExceptionally(CancellationException("Test cleanup"))
            requestObserver = null
        }
    }

    fun testStopBridgeServerForceClosesHungClientAndSuppressesPostCloseResponseWrite() {
        val das = DartAnalysisServerService.getInstance(project)
        var initClientFuture: CompletableFuture<*>? = null
        try {
            das.setSemanticTokensLegend(null)
            val legendFuture = das.semanticTokensLegendFuture

            withConnectedBridgeClient(gracefulCloseTimeoutMs = 50L) { ctx ->
                requireNotNull(ctx.manager.bridgeServer).isLspHighlightingEnabled = { true }
                initClientFuture = ctx.clientLauncher.remoteProxy.initialize(InitializeParams())
                waitUntil("initialize() should await semanticTokensLegendFuture") { legendFuture.numberOfDependents > 0 }

                // Hung client never sends shutdown/exit or closes its socket; stopBridgeServer() must
                // force-close the server-side socket once gracefulCloseTimeoutMs elapses.
                ctx.manager.stopBridgeServer()
                waitUntil("Hung client socket must be force-closed after timeout") { ctx.serverSideSocket.isClosed }

                // Completing legendFuture after the socket is already closed forces RemoteEndpoint to
                // write the RequestCancelled response onto the closed socket; wrapMessages must suppress it.
                legendFuture.complete(null)
                assertEmpty(ctx.severeRecords)
            }
        } finally {
            initClientFuture?.completeExceptionally(CancellationException("Test cleanup"))
            das.setSemanticTokensLegend(null)
        }
    }

    private fun assertFailsWithRequestCancelled(future: CompletableFuture<*>) {
        try {
            future.get(5, TimeUnit.SECONDS)
            fail("Expected RequestCancelled error")
        } catch (e: ExecutionException) {
            val rpcError = requireNotNull(e.cause as? ResponseErrorException) {
                "Expected ResponseErrorException, got ${e.cause}"
            }
            assertEquals(ResponseErrorCode.RequestCancelled.value, rpcError.responseError.code)
        }
    }

    private fun waitUntil(message: String, timeoutMs: Long = 5_000L, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!condition() && System.currentTimeMillis() < deadline) {
            Thread.sleep(10)
        }
        assertTrue(message, condition())
    }

    private class BridgeClientTestContext(
        val manager: DartBridgeLspServerManager,
        val clientSocket: Socket,
        val serverSideSocket: Socket,
        val clientLauncher: Launcher<DartLanguageServer>,
        val executor: ExecutorService,
        val severeRecords: List<LogRecord>,
    )

    private fun withConnectedBridgeClient(gracefulCloseTimeoutMs: Long, block: (BridgeClientTestContext) -> Unit) {
        // Detach the standalone setUp() bridge so only manager's bridge interacts with DAS.
        bridgeServer.stop()
        val manager = project.getService(DartBridgeLspServerManager::class.java)
        val previousTimeout = manager.gracefulCloseTimeoutMs
        val executor = Executors.newCachedThreadPool()
        val severeRecords = CopyOnWriteArrayList<LogRecord>()
        val remoteEndpointLogger = JulLogger.getLogger(RemoteEndpoint::class.java.name)
        val previousFilter = remoteEndpointLogger.filter
        var serverSideSocket: Socket? = null

        remoteEndpointLogger.filter = Filter { record ->
            if (record.level.intValue() >= Level.SEVERE.intValue()) {
                severeRecords.add(record)
                false
            } else {
                previousFilter?.isLoggable(record) ?: true
            }
        }

        try {
            manager.gracefulCloseTimeoutMs = gracefulCloseTimeoutMs
            assertTrue(manager.bindAndListenForConnections())
            Socket().use { clientSocket ->
                clientSocket.connect(InetSocketAddress(InetAddress.getLoopbackAddress(), manager.port), 5000)
                val clientLauncher = Launcher.Builder<DartLanguageServer>()
                    .setLocalService(mockClient)
                    .setRemoteInterface(DartLanguageServer::class.java)
                    .setExecutorService(executor)
                    .setInput(clientSocket.getInputStream())
                    .setOutput(clientSocket.getOutputStream())
                    .create()
                clientLauncher.startListening()

                waitUntil("Bridge manager should accept client connection") { manager.isClientConnected() }
                val acceptedSocket = requireNotNull(manager.activeClientSocket) { "Expected active client socket" }
                serverSideSocket = acceptedSocket
                block(BridgeClientTestContext(manager, clientSocket, acceptedSocket, clientLauncher, executor, severeRecords))
            }
        } finally {
            try {
                manager.gracefulCloseTimeoutMs = previousTimeout
                manager.stopBridgeServer()
                serverSideSocket?.let { socket ->
                    val deadline = System.currentTimeMillis() + 5_000L
                    while (!socket.isClosed && System.currentTimeMillis() < deadline) {
                        Thread.sleep(10)
                    }
                }
            } finally {
                executor.shutdownNow()
                try {
                    assertTrue(executor.awaitTermination(10, TimeUnit.SECONDS))
                } finally {
                    remoteEndpointLogger.filter = previousFilter
                }
            }
        }
    }

    fun testUpdateSubscriptionsOmitsNavigationWhenLspNavigationEnabled() {
        val previousExperimental = DartConfigurable.isExperimentalLspFeaturesEnabled(project)
        val das = DartAnalysisServerService.getInstance(project)

        fun latestSubscriptions(): JsonObject {
            capturedRequests.clear()
            das.updateSubscriptions()
            val request = requireNotNull(capturedRequests.find { it.get("method")?.asString == "analysis.setSubscriptions" }) {
                "analysis.setSubscriptions request should be sent"
            }
            return request.getAsJsonObject("params").getAsJsonObject("subscriptions")
        }

        try {
            DartConfigurable.setExperimentalLspFeaturesEnabled(project, true)
            withPinnedSdkVersion("3.15.0") {
                val lspNavSubscriptions = latestSubscriptions()
                assertFalse(
                    "NAVIGATION should be omitted when LSP navigation, code actions, and rename are enabled",
                    lspNavSubscriptions.has(AnalysisService.NAVIGATION),
                )
                assertTrue("OVERRIDES should still be subscribed", lspNavSubscriptions.has(AnalysisService.OVERRIDES))
            }

            withPinnedSdkVersion(DartAnalysisServerService.MIN_LSP_RENAME_SDK_VERSION) {
                val renameBoundarySubscriptions = latestSubscriptions()
                assertFalse(
                    "NAVIGATION should be omitted once SDK reaches MIN_LSP_RENAME_SDK_VERSION",
                    renameBoundarySubscriptions.has(AnalysisService.NAVIGATION),
                )
            }

            withPinnedSdkVersion("3.14.0-200.0.dev") {
                val renameGapSubscriptions = latestSubscriptions()
                assertTrue(
                    "NAVIGATION should remain subscribed while legacy local in-place rename is active",
                    renameGapSubscriptions.has(AnalysisService.NAVIGATION),
                )
            }

            withPinnedSdkVersion("3.14.0-100.0.dev") {
                val inlineGapSubscriptions = latestSubscriptions()
                assertTrue(
                    "NAVIGATION should remain subscribed while legacy DartInlineHandler is active",
                    inlineGapSubscriptions.has(AnalysisService.NAVIGATION),
                )
            }

            withPinnedSdkVersion("3.13.0") {
                val oldSdkSubscriptions = latestSubscriptions()
                assertTrue("NAVIGATION should be subscribed on SDK < 3.14", oldSdkSubscriptions.has(AnalysisService.NAVIGATION))
            }

            DartConfigurable.setExperimentalLspFeaturesEnabled(project, false)
            withPinnedSdkVersion("3.15.0") {
                val legacySubscriptions = latestSubscriptions()
                assertTrue(
                    "NAVIGATION should be subscribed when experimental LSP is disabled",
                    legacySubscriptions.has(AnalysisService.NAVIGATION),
                )
            }
        } finally {
            DartConfigurable.setExperimentalLspFeaturesEnabled(project, previousExperimental)
        }
    }

    fun testInitializeReanalysisDoesNotWipeFreshDiagnosticsViaDeferredClear() {
        val file = myFixture.addFileToProject("reanalyze.dart", "void main() { broken }").virtualFile
        val problemsView = DartProblemsView.getInstance(project)
        val das = DartAnalysisServerService.getInstance(project)
        val serviceClass = DartAnalysisServerService::class.java
        val initDoneField = serviceClass.getDeclaredField("myInitializationOnServerStartupDone").apply { isAccessible = true }
        val originalInitDone = initDoneField.getBoolean(das)

        try {
            initDoneField.setBoolean(das, true)
            bridgeServer.isLspHighlightingEnabled = { false }
            project.getService(DartBridgeLspServerManager::class.java).requestReanalyzeOnNextClientInitialize()

            requestObserver = { req ->
                if (req.get("method")?.asString == "analysis.reanalyze") {
                    // Simulate DAS publishing fresh diagnostics immediately upon receiving analysis.reanalyze,
                    // before any deferred invokeLater(ModalityState.nonModal()) tasks run on the EDT.
                    val error = AnalysisError(
                        AnalysisErrorSeverity.ERROR,
                        AnalysisErrorType.SYNTACTIC_ERROR,
                        DasLocation(file.path, 14, 6, 1, 15, 1, 21),
                        "Undefined name 'broken'",
                        null,
                        "undefined_identifier",
                        null,
                        null,
                        false
                    )
                    problemsView.updateErrorsForFile(file.path, listOf(error))
                }
            }

            bridgeServer.initialize(InitializeParams()).get(5, TimeUnit.SECONDS)
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()

            assertEquals(
                listOf("server.setClientCapabilities", "analysis.reanalyze"),
                capturedRequests.map { it.get("method")?.asString }
            )
            assertTrue(
                "Freshly published diagnostics must not be wiped by a deferred nonModal clearAllErrors()",
                problemsView.hasErrorsInScope(GlobalSearchScope.fileScope(project, file))
            )
        } finally {
            requestObserver = null
            initDoneField.setBoolean(das, originalInitDone)
            problemsView.clearAll()
        }
    }

    fun testIdenticalErrorsAreReprocessedAfterLspSettingChanged() {
        val file = myFixture.addFileToProject("toggle.dart", "void main() { broken }").virtualFile
        val das = DartAnalysisServerService.getInstance(project)
        val error = AnalysisError(
            AnalysisErrorSeverity.ERROR,
            AnalysisErrorType.SYNTACTIC_ERROR,
            DasLocation(file.path, 14, 6, 1, 15, 1, 21),
            "Undefined name 'broken'",
            null,
            "undefined_identifier",
            null,
            null,
            false
        )
        val errors = listOf(error)

        das.onLspDiagnosticsUpdated(file.path, errors)
        assertTrue(das.hasErrorsHashForFile(file.path))

        das.onExperimentalLspSettingChanged()
        assertFalse(
            "Error hashes must be forgotten so identical errors are re-processed",
            das.hasErrorsHashForFile(file.path)
        )

        das.onLspDiagnosticsUpdated(file.path, errors)
        assertTrue(das.hasErrorsHashForFile(file.path))
    }

    fun testReanalyzeRequestIsConsumedOnce() {
        val manager = project.getService(DartBridgeLspServerManager::class.java)
        assertFalse(manager.consumeReanalyzeOnNextClientInitialize())

        manager.requestReanalyzeOnNextClientInitialize()
        assertTrue(manager.consumeReanalyzeOnNextClientInitialize())
        assertFalse("Re-analysis must only be triggered once per request", manager.consumeReanalyzeOnNextClientInitialize())
    }

    private class MockLanguageClient : DartLanguageClient {
        var publishedDiagnostics: PublishDiagnosticsParams? = null
        var publishedClosingLabels: DartPublishClosingLabelsParams? = null
        var lastApplyWorkspaceEditParams: ApplyWorkspaceEditParams? = null
        var applyEditResult: ApplyWorkspaceEditResponse = ApplyWorkspaceEditResponse(true)
        var lastConfigurationParams: ConfigurationParams? = null
        var configurationResult: List<Any?> = emptyList()

        override fun publishClosingLabels(params: DartPublishClosingLabelsParams) {
            publishedClosingLabels = params
        }

        override fun openUri(params: DartOpenUriParams) {}

        override fun applyEdit(params: ApplyWorkspaceEditParams?): CompletableFuture<ApplyWorkspaceEditResponse> {
            lastApplyWorkspaceEditParams = params
            return CompletableFuture.completedFuture(applyEditResult)
        }

        override fun configuration(params: ConfigurationParams?): CompletableFuture<List<Any?>> {
            lastConfigurationParams = params
            return CompletableFuture.completedFuture(configurationResult)
        }

        override fun publishDiagnostics(diagnostics: PublishDiagnosticsParams?) {
            publishedDiagnostics = diagnostics
        }

        override fun telemetryEvent(`object`: Any?) {}
        override fun showMessage(messageParams: MessageParams?) {}
        override fun showMessageRequest(requestMessageParams: ShowMessageRequestParams?): CompletableFuture<MessageActionItem> {
            return CompletableFuture.completedFuture(null)
        }
        override fun logMessage(messageParams: MessageParams?) {}
    }
}
