/*
 * Copyright 2026 The Chromium Authors. All rights reserved.
 * Use of this source code is governed by a BSD-style license that can be
 * found in the LICENSE file.
 */
package com.jetbrains.lang.dart.lsp

import com.google.dart.server.AnalysisServerSocket
import com.google.dart.server.GetTypeHierarchyConsumer
import com.google.dart.server.DartLspWorkspaceApplyEditRequestConsumer
import com.google.dart.server.ShowMessageRequestConsumer
import com.google.dart.server.internal.remote.ByteLineReaderStream
import com.google.dart.server.internal.remote.RemoteAnalysisServerImpl
import com.google.dart.server.internal.remote.RequestSink
import com.google.dart.server.internal.remote.ResponseStream
import com.intellij.codeInsight.TargetElementUtil
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.actionSystem.ex.ActionUtil
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.impl.NonBlockingReadActionImpl
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.progress.EmptyProgressIndicator
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.dartlsp.api.Lsp4jServer
import com.intellij.platform.dartlsp.api.LspCommunicationChannel
import com.intellij.platform.dartlsp.api.LspServerDescriptor
import com.intellij.platform.dartlsp.api.LspServerManager
import com.intellij.platform.dartlsp.api.LspServerState
import com.intellij.platform.dartlsp.impl.LspServerImpl
import com.intellij.platform.dartlsp.impl.LspServerManagerImpl
import com.intellij.pom.PomTargetPsiElement
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiManager
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.LocalSearchScope
import com.intellij.psi.search.SearchScope
import com.intellij.psi.search.searches.DefinitionsScopedSearch
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.CodeInsightTestUtil
import com.intellij.util.Processor
import com.jetbrains.lang.dart.DartCodeInsightFixtureTestCase
import com.jetbrains.lang.dart.analyzer.DartAnalysisServerService
import com.jetbrains.lang.dart.ide.findUsages.DartTargetElementEvaluator
import com.jetbrains.lang.dart.psi.DartClass
import com.jetbrains.lang.dart.psi.DartComponentName
import com.jetbrains.lang.dart.sdk.DartConfigurable
import org.dartlang.analysis.server.protocol.DartLspApplyWorkspaceEditParams
import org.dartlang.analysis.server.protocol.MessageAction
import org.eclipse.lsp4j.*
import org.eclipse.lsp4j.jsonrpc.Launcher
import org.eclipse.lsp4j.jsonrpc.ResponseErrorException
import org.eclipse.lsp4j.jsonrpc.messages.Either
import org.eclipse.lsp4j.jsonrpc.messages.ResponseError
import org.eclipse.lsp4j.services.LanguageClient
import org.eclipse.lsp4j.services.TextDocumentService
import org.eclipse.lsp4j.services.WorkspaceService
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Callable
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.Future

/** Exercises the real action and rich Dart PSI, not a manually constructed POM target. */
class DartLspImplementationNavigationTest : DartCodeInsightFixtureTestCase() {
    fun testDartEvaluatorDoesNotReferenceInternalActionContextApi() {
        val evaluator = DartTargetElementEvaluator::class.java
        val bytecode = requireNotNull(evaluator.getResourceAsStream("DartTargetElementEvaluator.class")).use {
            it.readBytes().toString(Charsets.ISO_8859_1)
        }
        for (symbol in listOf("com/intellij/openapi/actionSystem/ex/ActionUtil", "ActionContextElement")) {
            assertFalse("Dart evaluator must not reference internal action API: $symbol", bytecode.contains(symbol))
        }
    }

    fun testDeclarationActionUsesImplementationAtExactCrossFileOffset() = withSession { session ->
        session.navigate("abstract class So<caret>urce {}")
    }

    fun testReferenceActionUsesImplementationAtCaretRatherThanResolvedDeclaration() = withSession { session ->
        session.navigate("abstract class Source {}\nvoid main(Source value) { Sou<caret>rce other = value; }")
    }

    fun testEmptyResponseDoesNotNavigateOrFallBack() = withSession { session ->
        session.result = Either.forLeft(emptyList())
        session.reject()
    }

    fun testNullResponseDoesNotNavigateOrFallBack() = withSession { session ->
        session.result = null
        session.reject()
    }

    fun testErrorResponseDoesNotNavigateOrFallBack() = withSession { session ->
        session.error = ResponseErrorException(ResponseError(-32603, "Unavailable", null))
        session.reject()
    }

    fun testMethodNotFoundDoesNotNavigateOrFallBack() = withSession { session ->
        session.error = ResponseErrorException(ResponseError(-32601, "Unavailable", null))
        session.reject()
    }

    fun testLocationAndLocationLinkResponsesNormalizeAndDeduplicate() = withSession { session ->
        session.checkNormalizedTargets()
    }

    fun testRestrictedDefinitionsScopeExcludesOutsideImplementation() = withSession { session ->
        session.checkScopedTargets(restricted = true)
    }

    fun testAllDefinitionsScopeRetainsBothImplementations() = withSession { session ->
        session.checkScopedTargets(restricted = false)
    }

    fun testLocalDefinitionsScopeRetainsOnlyImplementationInsideDeclaration() = withSession { session ->
        session.checkLocalScopedTargets()
    }

    fun testCanceledSearchStopsBeforeResolvingNextResult() = withSession { it.checkCancellation() }

    // These exercise public target lookup and search with the specified context, not the popup UI.
    fun testQuickImplementationsContextRetainsLegacyRouting() = withSession {
        it.checkNonImplementationRouting("QuickImplementations")
    }

    fun testNullContextTargetLookupRetainsLegacyRoutingForHover() = withSession {
        it.checkNonImplementationRouting(null)
    }

    fun testDynamicImplementationCapabilityIsRespected() = withSession(capability = null) { session ->
        session.registerImplementation()
        session.navigate("abstract class So<caret>urce {}")
    }

    fun testDefinitionTargetLookupIsUnchanged() = withSession { it.preserveTargetLookup("GotoDeclaration") }
    fun testTypeDefinitionTargetLookupIsUnchanged() = withSession { it.preserveTargetLookup("GotoTypeDeclaration") }
    fun testSuperTargetLookupIsUnchanged() = withSession { it.preserveTargetLookup("GotoSuperMethod") }

    fun testMissingCapabilityDoesNotIntercept() = withSession(capability = null) { it.noInterception() }
    fun testDisabledCapabilityDoesNotIntercept() = withSession(capability = false) { it.noInterception() }
    fun testDisabledCustomizerPreservesLegacyAction() = withSession(enabled = false) { it.noInterception() }

    private fun withSession(enabled: Boolean = true, capability: Boolean? = true, action: (Session) -> Unit) {
        val previous = DartConfigurable.isExperimentalLspFeaturesEnabled(project)
        DartConfigurable.setExperimentalLspFeaturesEnabled(project, enabled)
        try {
            Session(capability).use { session ->
                session.connect()
                action(session)
            }
        } finally {
            DartConfigurable.setExperimentalLspFeaturesEnabled(project, previous)
        }
    }

    private inner class Session(private val capability: Boolean?) : AutoCloseable {
        private val target = myFixture.addFileToProject("target.dart", "// target\nclass Concrete {}\nclass Other {}\n").virtualFile
        private val listener = ServerSocket(0)
        private val executor = Executors.newCachedThreadPool()
        private var socket: Socket? = null
        private var listening: Future<Void>? = null
        private lateinit var client: LanguageClient
        private val manager = LspServerManager.getInstance(project)
        private val das = DartAnalysisServerService.getInstance(project)
        private val requests = CopyOnWriteArrayList<ImplementationParams>()
        private val hierarchy = CopyOnWriteArrayList<Triple<String, Int, Boolean>>()
        private var source: VirtualFile? = null
        private var outsideTarget: VirtualFile? = null
        var result: Either<List<Location>, List<LocationLink>>? = Either.forLeft(
            listOf(Location(target.url, Range(Position(1, 6), Position(1, 14)))))
        var error: Throwable? = null
        private var onResolveTargetUri: (String) -> Unit = {}
        private val legacy = object : RemoteAnalysisServerImpl(object : AnalysisServerSocket {
            override fun getErrorStream(): ByteLineReaderStream? = null
            override fun getRequestSink(): RequestSink? = null
            override fun getResponseStream(): ResponseStream? = null
            override fun isOpen() = true
            override fun start() {}
            override fun stop() {}
        }) {
            override fun search_getTypeHierarchy(file: String, offset: Int, superOnly: Boolean, consumer: GetTypeHierarchyConsumer) {
                hierarchy.add(Triple(file, offset, superOnly))
                consumer.computedHierarchy(emptyList())
            }
            override fun server_shutdown() {}
            override fun server_openUrlRequest(url: String?) {}
            override fun server_showMessageRequest(
                messageType: String?, message: String?, actions: MutableList<MessageAction>?,
                consumer: ShowMessageRequestConsumer?
            ) {}
            override fun lsp_workspaceApplyEdit(
                params: DartLspApplyWorkspaceEditParams?,
                consumer: DartLspWorkspaceApplyEditRequestConsumer?
            ) {}
        }

        fun connect() {
            das.setServer(legacy)
            assertEmpty(das.search_getTypeHierarchy(target, 0, false))
            assertEquals(listOf(Triple(das.getFileUri(target), 0, false)), hierarchy.toList())
            hierarchy.clear()
            val accepted = ApplicationManager.getApplication().executeOnPooledThread(Callable { listener.accept() })
            val descriptor = object : LspServerDescriptor(project, "Implementation test") {
                override val lspCustomization = DartLspServerDescriptor(project).lspCustomization
                override val lspCommunicationChannel = LspCommunicationChannel.Socket(listener.localPort, startProcess = false)
                override fun isSupportedFile(file: VirtualFile) = file.extension == "dart"
                override fun getFileUri(file: VirtualFile) = file.url
                override fun findFileByUri(fileUri: String): VirtualFile? {
                    onResolveTargetUri(fileUri)
                    return when (fileUri) {
                        target.url -> target
                        outsideTarget?.url -> outsideTarget
                        source?.url -> source
                        else -> null
                    }
                }
            }
            manager.ensureServerStarted(DartLspServerSupportProvider::class.java, descriptor)
            waitFor("Socket accepted") { accepted.isDone }
            val connected = accepted.get().also { socket = it }
            val endpoint = object : Lsp4jServer, TextDocumentService, WorkspaceService {
                override fun implementation(params: ImplementationParams): CompletableFuture<Either<List<Location>, List<LocationLink>>> {
                    requests.add(params)
                    return error?.let { CompletableFuture.failedFuture(it) } ?: CompletableFuture.completedFuture(result)
                }
                override fun initialize(params: InitializeParams) = CompletableFuture.completedFuture(InitializeResult(ServerCapabilities().apply {
                    capability?.let { setImplementationProvider(it) }
                }))
                override fun shutdown() = CompletableFuture.completedFuture<Any>(null)
                override fun exit() {}
                override fun getTextDocumentService(): TextDocumentService = this
                override fun getWorkspaceService(): WorkspaceService = this
                override fun didOpen(params: DidOpenTextDocumentParams) {}
                override fun didChange(params: DidChangeTextDocumentParams) {}
                override fun didClose(params: DidCloseTextDocumentParams) {}
                override fun didSave(params: DidSaveTextDocumentParams) {}
                override fun didChangeConfiguration(params: DidChangeConfigurationParams) {}
                override fun didChangeWatchedFiles(params: DidChangeWatchedFilesParams) {}
            }
            val launcher = Launcher.Builder<LanguageClient>().setLocalService(endpoint).setRemoteInterface(LanguageClient::class.java)
                .setInput(connected.getInputStream()).setOutput(connected.getOutputStream()).setExecutorService(executor).create()
            client = launcher.remoteProxy
            listening = launcher.startListening()
            waitFor("Running server") { manager.getServersForProvider(DartLspServerSupportProvider::class.java).any { it.state == LspServerState.Running } }
        }

        fun registerImplementation() {
            val registered = client.registerCapability(RegistrationParams(listOf(
                Registration("implementation-test", "textDocument/implementation", ImplementationRegistrationOptions()))))
            waitFor("Dynamic implementation registered") { registered.isDone }
            registered.get()
        }

        private fun openSource(text: String = "abstract class So<caret>urce {}") {
            source = myFixture.configureByText("source.dart", text).virtualFile
            manager.getServersForProvider(DartLspServerSupportProvider::class.java).forEach {
                (it as LspServerImpl).documentSyncManager.openForOpenedOrUnsavedFiles()
            }
            NonBlockingReadActionImpl.waitForAsyncTaskCompletion()
            // Startup/file-open notifications must finish before the action chooses its provider.
            waitFor("Source opened by LSP") {
                LspServerManagerImpl.getInstanceImpl(project)
                    .getServersWithThisFileOpen(requireNotNull(source)).isNotEmpty()
            }
        }

        private fun inActionContext(actionId: String, body: () -> Unit) {
            val action = requireNotNull(ActionManager.getInstance().getAction(actionId))
            val context = SimpleDataContext.builder()
                .add(CommonDataKeys.PROJECT, project)
                .add(CommonDataKeys.EDITOR, myFixture.editor)
                .add(CommonDataKeys.PSI_FILE, myFixture.file).build()
            val event = AnActionEvent.createFromAnAction(action, null, "test", context)
            ActionUtil.performDumbAwareWithCallbacks(action, event) { body() }
        }

        private fun invoke(
            text: String = "abstract class So<caret>urce {}",
            collectTargets: Boolean = false,
            searchScope: SearchScope? = null
        ): Array<PsiElement>? {
            openSource(text)
            if (!collectTargets && searchScope == null) {
                myFixture.performEditorAction(IdeActions.ACTION_GOTO_IMPLEMENTATION)
                return null
            }
            var targets: Array<PsiElement>? = null
            inActionContext(IdeActions.ACTION_GOTO_IMPLEMENTATION) {
                if (searchScope == null) {
                    targets = CodeInsightTestUtil.gotoImplementation(myFixture.editor, myFixture.file)?.targets
                } else {
                    val element = requireNotNull(TargetElementUtil.findTargetElement(
                        myFixture.editor, TargetElementUtil.getInstance().allAccepted))
                    assertTrue("Implementation action must create an LSP POM target", element is PomTargetPsiElement)
                    targets = DefinitionsScopedSearch.search(element, searchScope).findAll().toTypedArray()
                }
            }
            return targets
        }

        fun checkCancellation() {
            openSource()
            val missingUri = "temp:///missing.dart"
            val range = Range(Position(1, 6), Position(1, 14))
            result = Either.forLeft(listOf(Location(missingUri, range), Location(target.url, range)))

            val indicator = EmptyProgressIndicator()
            val visited = mutableListOf<String>()
            val delivered = mutableListOf<PsiElement>()
            // Response normalization resolves both URIs once. Cancel on the second lookup of the
            // missing URI, when the searcher is processing the first result and will discard it.
            var missingLookups = 0
            onResolveTargetUri = { uri ->
                if (uri == missingUri || uri == target.url) visited.add(uri)
                if (uri == missingUri && ++missingLookups == 2) indicator.cancel()
            }
            var canceled = false
            inActionContext(IdeActions.ACTION_GOTO_IMPLEMENTATION) {
                val element = requireNotNull(TargetElementUtil.findTargetElement(
                    myFixture.editor, TargetElementUtil.getInstance().allAccepted))
                assertTrue(element is PomTargetPsiElement)
                try {
                    ProgressManager.getInstance().runProcess(Runnable {
                        DefinitionsScopedSearch.search(element).forEach(Processor {
                            delivered.add(it)
                            true
                        })
                    }, indicator)
                } catch (_: ProcessCanceledException) {
                    canceled = true
                }
            }
            assertEquals(1, requests.size)
            assertEquals(requireNotNull(source).url, requests.single().textDocument.uri)
            assertEquals(Position(0, "abstract class So".length), requests.single().position)
            assertTrue(indicator.isCanceled)
            assertEquals("Cancellation must stop before resolving the next result URI",
                         listOf(missingUri, target.url, missingUri), visited)
            assertTrue("The public search must propagate cancellation", canceled)
            assertEmpty(delivered)
            assertEmpty(hierarchy)
            assertFalse(FileEditorManager.getInstance(project).isFileOpen(target))
        }

        fun checkNonImplementationRouting(actionId: String?) {
            openSource()
            val lookupAndSearch = {
                val element = TargetElementUtil.findTargetElement(
                    myFixture.editor, TargetElementUtil.getInstance().allAccepted)
                assertTrue(element is DartComponentName)
                assertEquals("Source", (element as DartComponentName).name)
                assertEmpty(DefinitionsScopedSearch.search(element).findAll())
            }
            if (actionId == null) lookupAndSearch() else inActionContext(actionId, lookupAndSearch)
            assertEmpty(requests)
            assertEquals(listOf(Triple(das.getFileUri(requireNotNull(source)), "abstract class ".length, false)), hierarchy)
            assertFalse(FileEditorManager.getInstance(project).isFileOpen(target))
        }

        fun preserveTargetLookup(actionId: String) {
            myFixture.configureByText("source.dart", "abstract class So<caret>urce {}")
            val action = ActionManager.getInstance().getAction(actionId)
            assertNotNull(action)
            val context = SimpleDataContext.builder()
                .add(CommonDataKeys.PROJECT, project)
                .add(CommonDataKeys.EDITOR, myFixture.editor)
                .add(CommonDataKeys.PSI_FILE, myFixture.file).build()
            val event = AnActionEvent.createFromAnAction(action, null, "test", context)
            var target: PsiElement? = null
            ActionUtil.performDumbAwareWithCallbacks(action, event) {
                target = TargetElementUtil.findTargetElement(myFixture.editor,
                    TargetElementUtil.getInstance().allAccepted)
            }
            assertTrue(target is DartComponentName)
            assertEquals("Source", (target as DartComponentName).name)
            assertEquals(15, requireNotNull(target).textOffset)
            assertEmpty(requests)
            assertEmpty(hierarchy)
        }

        fun checkNormalizedTargets() {
            val ranges = listOf(Range(Position(1, 6), Position(1, 14)), Range(Position(2, 6), Position(2, 11)))
            for (links in listOf(false, true)) {
                result = if (links) Either.forRight((ranges + ranges.first()).map {
                    LocationLink(target.url, Range(Position(0, 0), Position(2, 14)), it)
                }) else Either.forLeft((ranges + ranges.first()).map { Location(target.url, it) })
                val targets = requireNotNull(invoke(collectTargets = true))
                assertEquals(2, targets.size)
                assertEquals(listOf("Concrete", "Other"), targets.map { (it as PsiNamedElement).name })
                assertEquals(listOf(16, 34), targets.map { it.textOffset })
                assertTrue(targets.all { it.containingFile.virtualFile == target })
                assertFalse(FileEditorManager.getInstance(project).isFileOpen(target))
                assertEmpty(hierarchy)
            }
        }

        fun checkScopedTargets(restricted: Boolean) {
            val outside = myFixture.addFileToProject("outside.dart", "// outside\nclass Outside {}\n").virtualFile
            outsideTarget = outside
            result = Either.forLeft(listOf(
                Location(target.url, Range(Position(1, 6), Position(1, 14))),
                Location(outside.url, Range(Position(1, 6), Position(1, 13)))
            ))
            val fileScope = GlobalSearchScope.fileScope(project, target)
            assertTrue("Restricted scope must contain the allowed target", fileScope.contains(target))
            assertFalse("Restricted scope must exclude the outside target", fileScope.contains(outside))
            val scope = if (restricted) fileScope else GlobalSearchScope.allScope(project)
            if (!restricted) {
                assertTrue(scope.contains(target))
                assertTrue(scope.contains(outside))
            }
            assertEmpty(requests)
            val targets = requireNotNull(invoke(searchScope = scope))
            // A result mismatch is meaningful only after the real endpoint received the source/caret query.
            assertEquals(1, requests.size)
            assertEquals(requireNotNull(source).url, requests.single().textDocument.uri)
            assertEquals(Position(0, "abstract class So".length), requests.single().position)
            assertEmpty("Public LSP search must not fall back to legacy hierarchy", hierarchy)
            assertFalse(FileEditorManager.getInstance(project).isFileOpen(target))
            assertFalse(FileEditorManager.getInstance(project).isFileOpen(outside))
            val expected = listOf(target to "// target\nclass ".length) +
                if (restricted) emptyList() else listOf(outside to "// outside\nclass ".length)
            val targetOrder = compareBy<Pair<VirtualFile, Int>>({ it.first.url }, { it.second })
            assertEquals("Public DefinitionsScopedSearch must respect its explicit scope",
                         expected.sortedWith(targetOrder),
                         targets.map { it.containingFile.virtualFile to it.textOffset }.sortedWith(targetOrder))
        }

        fun checkLocalScopedTargets() {
            val targetPsi = requireNotNull(PsiManager.getInstance(project).findFile(target))
            val declaration = requireNotNull(PsiTreeUtil.getParentOfType(
                targetPsi.findElementAt(16), DartClass::class.java))
            val scope = LocalSearchScope(declaration)
            assertTrue(scope.containsRange(targetPsi, TextRange.from(16, 0)))
            assertFalse(scope.containsRange(targetPsi, TextRange.from(34, 0)))
            result = Either.forLeft(listOf(
                Location(target.url, Range(Position(1, 6), Position(1, 14))),
                Location(target.url, Range(Position(2, 6), Position(2, 11)))
            ))
            assertEmpty(requests)
            val targets = requireNotNull(invoke(searchScope = scope))
            assertEquals(1, requests.size)
            assertEquals(requireNotNull(source).url, requests.single().textDocument.uri)
            assertEquals(Position(0, "abstract class So".length), requests.single().position)
            assertEmpty("Public LSP search must not fall back to legacy hierarchy", hierarchy)
            assertFalse(FileEditorManager.getInstance(project).isFileOpen(target))
            assertEquals(listOf(target to 16), targets.map { it.containingFile.virtualFile to it.textOffset })
        }

        fun navigate(text: String) {
            val caret = text.indexOf("<caret>")
            invoke(text)
            waitFor("Implementation navigated") { FileEditorManager.getInstance(project).selectedFiles.contains(target) }
            // The handler may query both its initial and deep-search phases; neither is a cached Dart request.
            assertTrue(requests.isNotEmpty())
            val prefix = text.substring(0, caret)
            requests.forEach { request ->
                assertEquals(requireNotNull(source).url, request.textDocument.uri)
                assertEquals(Position(prefix.count { it == '\n' }, prefix.substringAfterLast('\n').length), request.position)
            }
            assertEquals("// target\nclass ".length,
                         requireNotNull(FileEditorManager.getInstance(project).selectedTextEditor).caretModel.offset)
            assertEmpty("LSP must not request legacy hierarchy", hierarchy)
        }

        fun reject() {
            invoke()
            assertFalse(FileEditorManager.getInstance(project).isFileOpen(target))
            assertEquals(source, FileEditorManager.getInstance(project).selectedFiles.single())
            assertEquals("abstract class So".length, myFixture.editor.caretModel.offset)
            assertEquals("abstract class Source {}", myFixture.editor.document.text)
            assertEquals(1, requests.size)
            assertEmpty(hierarchy)
        }

        fun noInterception() {
            invoke()
            assertEmpty("Unavailable LSP implementation must not receive a request", requests)
            assertFalse(FileEditorManager.getInstance(project).isFileOpen(target))
            if (!DartConfigurable.isExperimentalLspFeaturesEnabled(project)) {
                assertTrue("OFF must still reach the legacy hierarchy", hierarchy.isNotEmpty())
            } else {
                assertEmpty("Implementation UI must not fall back when capability is unavailable", hierarchy)
            }
        }

        override fun close() {
            try {
                NonBlockingReadActionImpl.waitForAsyncTaskCompletion()
                manager.stopServers(DartLspServerSupportProvider::class.java)
                waitFor("Stopped server") { manager.getServersForProvider(DartLspServerSupportProvider::class.java).none { it.state == LspServerState.Running } }
            } finally {
                das.setServer(null)
                socket?.close()
                listener.close()
                listening?.let { waitFor("Listener stopped") { it.isDone } }
                executor.shutdownNow()
                waitFor("Executor stopped") { executor.isTerminated }
            }
        }
    }

    private fun waitFor(description: String, condition: () -> Boolean) =
        PlatformTestUtil.waitWithEventsDispatching(description, condition, 10)
}
