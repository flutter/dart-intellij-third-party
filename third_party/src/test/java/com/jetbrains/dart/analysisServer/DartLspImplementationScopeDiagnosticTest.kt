// Copyright 2026 The Chromium Authors. All rights reserved.
// Use of this source code is governed by a BSD-style license that can be found in the LICENSE file.
package com.jetbrains.dart.analysisServer

import com.google.dart.server.RequestListener
import com.google.dart.server.ResponseListener
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.intellij.codeInsight.navigation.GotoImplementationHandler
import com.intellij.codeInsight.navigation.GotoTargetHandler
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.actionSystem.ex.ActionUtil
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.extensions.LoadingOrder
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.roots.LibraryOrderEntry
import com.intellij.openapi.roots.ProjectFileIndex
import com.intellij.openapi.ui.JBListUpdater
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.Ref
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.dartlsp.api.LspServer
import com.intellij.platform.dartlsp.api.LspServerManager
import com.intellij.platform.dartlsp.api.LspServerManagerListener
import com.intellij.platform.dartlsp.util.getOffsetInDocument
import com.intellij.pom.PomTargetPsiElement
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiManager
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.LocalSearchScope
import com.intellij.psi.search.SearchScope
import com.intellij.psi.search.searches.DefinitionsScopedSearch
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.builders.EmptyModuleFixtureBuilder
import com.intellij.testFramework.fixtures.CodeInsightFixtureTestCase
import com.intellij.testFramework.fixtures.impl.CodeInsightTestFixtureImpl
import com.intellij.testFramework.fixtures.impl.TempDirTestFixtureImpl
import com.intellij.ui.CollectionListModel
import com.intellij.ui.components.JBList
import com.intellij.ui.popup.ComponentPopupBuilderImpl
import com.intellij.usages.UsageView
import com.intellij.util.QueryExecutor
import com.jetbrains.lang.dart.DartFileListener
import com.jetbrains.lang.dart.analyzer.DartAnalysisServerService
import com.jetbrains.lang.dart.lsp.DartBridgeLspServerManager
import com.jetbrains.lang.dart.lsp.DartLspServerDescriptor
import com.jetbrains.lang.dart.sdk.DartConfigurable
import com.jetbrains.lang.dart.sdk.DartPackagesLibraryType
import com.jetbrains.lang.dart.sdk.DartSdk
import com.jetbrains.lang.dart.util.DartTestUtils
import org.eclipse.lsp4j.Position
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** Observes the real action; neither the query scope nor the search results are replaced. */
class DartLspImplementationScopeDiagnosticTest : CodeInsightFixtureTestCase<EmptyModuleFixtureBuilder<*>>() {
    private val outside = TempDirTestFixtureImpl()
    private var previousFlag = false

    override fun setUp() {
        super.setUp()
        previousFlag = DartConfigurable.isExperimentalLspFeaturesEnabled(project)
        outside.setUp()
        // The helper resets the flag. Enable LSP only after SDK setup, before the first DAS request.
        DartTestUtils.configureDartSdk(myModule, myFixture.testRootDisposable, true, false)
        DartConfigurable.setExperimentalLspFeaturesEnabled(project, true)
        (myFixture as CodeInsightTestFixtureImpl).canChangeDocumentDuringHighlighting(true)
    }

    override fun tearDown() {
        try {
            DartConfigurable.setExperimentalLspFeaturesEnabled(project, previousFlag)
        } finally {
            try {
                super.tearDown()
            } finally {
                // Keep physical imports alive until the project, DAS and bridge have been disposed.
                outside.tearDown()
            }
        }
    }

    fun testProjectPositiveControl() {
        val file = myFixture.addFileToProject("main.dart", fixtureClasses + "void main(Ba<caret>se value) {}\n")
        myFixture.configureFromExistingVirtualFile(file.virtualFile)
        val result = diagnose("project", "content")
        val expected = Key(file.virtualFile.url, file.text.indexOf("Concrete"))
        assertEquals("Cold project response must contain exactly Concrete", setOf(expected), result.rawKeys)
        assertEquals(setOf(expected), result.candidates)
        assertTrue(ProjectFileIndex.getInstance(project).isInContent(file.virtualFile))
    }

    fun testOfflinePackageLibrary() {
        outside.createFile("offline_scope/pubspec.yaml", "name: offline_scope\n")
        val dependency = outside.createFile("offline_scope/lib/scope.dart", fixtureClasses)
        val rootUri = Path.of(outside.tempDirPath, "offline_scope").toUri().toString().trimEnd('/') + "/"
        myFixture.addFileToProject("pubspec.yaml", "name: scope_diagnostic\ndependencies:\n  offline_scope: any\n")
        val config = JsonObject().apply {
            addProperty("configVersion", 2)
            add("packages", JsonParser.parseString("""
                [{"name":"offline_scope","rootUri":"$rootUri","packageUri":"lib/","languageVersion":"3.0"}]
            """.trimIndent()))
        }
        myFixture.addFileToProject(".dart_tool/package_config.json", config.toString())
        IndexingTestUtil.waitUntilIndexesAreReady(project)
        DartFileListener.scheduleDartPackageRootsUpdate(project)
        PlatformTestUtil.waitWithEventsDispatching("Dart Packages owns offline dependency", {
            read { libraries(dependency).contains(DartPackagesLibraryType.DART_PACKAGES_LIBRARY_NAME) }
        }, 20)
        IndexingTestUtil.waitUntilIndexesAreReady(project)
        assertFalse(ProjectFileIndex.getInstance(project).isInContent(dependency))
        assertTrue(ProjectFileIndex.getInstance(project).isInLibrary(dependency))
        configureSource("import 'package:offline_scope/scope.dart';\nvoid main(Ba<caret>se value) {}\n")
        val result = diagnose("offline-cache-fixture (not installed user cache)", "package")
        val expected = Key(dependency.url, fixtureClasses.indexOf("Concrete"))
        assertEquals("Dependency category requires a real server target", setOf(expected), result.rawKeys)
        assertEquals("Registered package target should survive the actual action scope", setOf(expected), result.candidates)
    }

    fun testSdkProbe() {
        configureSource("import 'dart:collection';\nvoid main(Li<caret>stBase value) {}\n")
        // ListBase has SDK subclasses, but DAS may not enumerate unreferenced SDK implementations.
        diagnose("sdk ListBase probe", "sdk")
    }

    fun testExternalNonLibraryProbe() {
        val external = outside.createFile("external.dart", fixtureClasses)
        assertFalse(ProjectFileIndex.getInstance(project).isInContent(external))
        assertFalse(ProjectFileIndex.getInstance(project).isInLibrary(external))
        val uri = Path.of(outside.tempDirPath, "external.dart").toUri()
        configureSource("import '$uri';\nvoid main(Ba<caret>se value) {}\n")
        val result = diagnose("external non-library probe", "external")
        if (result.rawKeys.isNotEmpty()) {
            assertEquals("A returned external candidate must be the real imported Concrete",
                         setOf(Key(external.url, fixtureClasses.indexOf("Concrete"))), result.rawKeys)
        }
    }

    private fun configureSource(text: String) {
        myFixture.configureByText("main.dart", text)
    }

    private fun startBridge() {
        val opened = AtomicBoolean()
        val source = myFixture.file.virtualFile
        LspServerManager.getInstance(project).addLspServerManagerListener(object : LspServerManagerListener {
            override fun fileOpened(server: LspServer, file: VirtualFile) {
                if (file == source) opened.set(true)
            }
        }, myFixture.testRootDisposable, true)
        project.getService(DartBridgeLspServerManager::class.java).startBridgeServer()
        PlatformTestUtil.waitWithEventsDispatching("Bridge opened diagnostic source", opened::get, 20)
    }

    private fun invokeAction(): GotoTargetHandler.GotoData {
        val action = ActionManager.getInstance().getAction(IdeActions.ACTION_GOTO_IMPLEMENTATION)
        val context = SimpleDataContext.builder().add(CommonDataKeys.PROJECT, project)
            .add(CommonDataKeys.EDITOR, myFixture.editor).add(CommonDataKeys.PSI_FILE, myFixture.file).build()
        val event = AnActionEvent.createFromAnAction(action, null, "scope diagnostic", context)
        var data: GotoTargetHandler.GotoData? = null
        ActionUtil.performDumbAwareWithCallbacks(action, event) {
            data = collectHandlerCandidates()
        }
        return requireNotNull(data) { "Real implementation handler returned no GotoData" }
    }

    private fun collectHandlerCandidates(): GotoTargetHandler.GotoData {
        // Same handler/updater recipe as CodeInsightTestUtil.gotoImplementation, with a bounded wait.
        val data = requireNotNull(GotoImplementationHandler().getSourceAndTargetElements(myFixture.editor, myFixture.file))
        data.initPresentations()
        val task = data.listUpdaterTask ?: return data
        val list = JBList<Any>(CollectionListModel<Any>(mutableListOf()))
        val popup = ComponentPopupBuilderImpl(list, null).createPopup()
        task.init(popup, JBListUpdater(list), Ref.create<UsageView>())
        try {
            task.queue()
            PlatformTestUtil.waitWithEventsDispatching("Handler collected implementation candidates", task::isFinished, 30)
        } finally {
            task.cancelTask()
            Disposer.dispose(popup)
        }
        return data
    }

    private fun diagnose(label: String, category: String): Outcome {
        myFixture.doHighlighting()
        startBridge()
        val descriptor = DartLspServerDescriptor(project)
        val phases = CopyOnWriteArrayList<Phase>()
        val currentPhase = AtomicInteger(-1)
        val requests = CopyOnWriteArrayList<Request>()
        val responses = ConcurrentHashMap<String, JsonObject>()
        val legacy = AtomicInteger()
        val observer = QueryExecutor<PsiElement, DefinitionsScopedSearch.SearchParameters> { parameters, _ ->
            read {
                val source = parameters.element
                val phase = Phase(phases.size, parameters.scope, source,
                    "${source.javaClass.name}/pom=${(source as? PomTargetPsiElement)?.target?.javaClass?.name}" +
                    "/file=${source.containingFile?.virtualFile?.url}/language=${source.language.id}")
                phases.add(phase)
                currentPhase.set(phase.index)
            }
            true // Passive: no consumer calls, no replacement scope, no short circuit.
        }
        DefinitionsScopedSearch.EP_NAME.point.registerExtension(observer, LoadingOrder.FIRST, myFixture.testRootDisposable)
        val requestListener = RequestListener { json ->
            val outer = JsonParser.parseString(json).asJsonObject
            if (outer.get("method")?.asString == "search.getTypeHierarchy") legacy.incrementAndGet()
            if (outer.get("method")?.asString == "lsp.handle") {
                val inner = outer.getAsJsonObject("params").getAsJsonObject("lspMessage")
                if (inner.get("method")?.asString == "textDocument/implementation") {
                    requests.add(Request(outer.get("id").asString, currentPhase.get(), inner.deepCopy()))
                }
            }
        }
        val responseListener = ResponseListener { json ->
            val outer = JsonParser.parseString(json).asJsonObject
            outer.get("id")?.let { responses[it.asString] = outer }
        }
        val das = DartAnalysisServerService.getInstance(project)
        das.addRequestListener(requestListener)
        das.addResponseListener(responseListener)
        try {
            val sourceUri = descriptor.getFileUri(myFixture.file.virtualFile)
            val sourceDocument = myFixture.editor.document
            val sourceOffset = myFixture.caretOffset
            val sourceLine = sourceDocument.getLineNumber(sourceOffset)
            val sourceColumn = sourceOffset - sourceDocument.getLineStartOffset(sourceLine)
            val data = invokeAction()
            assertFalse("$label: cold action must send an implementation request", requests.isEmpty())
            PlatformTestUtil.waitWithEventsDispatching("Correlated implementation responses", {
                requests.all { responses.containsKey(it.id) }
            }, 20)
            assertFalse("$label: actual query scope must be observed", phases.isEmpty())
            val decoded = mutableListOf<Decoded>()
            for (request in requests) {
                ProgressManager.checkCanceled()
                val response = requireNotNull(responses[request.id])
                assertTrue("Request must follow a recorded query", request.phase in phases.indices)
                assertTrue("Action search must use the platform POM", phases[request.phase].source is PomTargetPsiElement)
                val params = request.inner.getAsJsonObject("params")
                assertEquals(sourceUri, params.getAsJsonObject("textDocument").get("uri").asString)
                val position = params.getAsJsonObject("position")
                assertEquals(sourceLine, position.get("line").asInt)
                assertEquals(sourceColumn, position.get("character").asInt)
                assertNull("Outer DAS error: $response", response.get("error"))
                val inner = requireNotNull(response.getAsJsonObject("result")?.getAsJsonObject("lspResponse"))
                assertEquals("Inner response must match request", request.inner.get("id"), inner.get("id"))
                assertNull("Inner LSP error: $inner", inner.get("error"))
                val result = requireNotNull(inner.get("result")) { "Missing result is not an empty response: $inner" }
                if (!result.isJsonNull) {
                    assertTrue("Expected Location[] or LocationLink[]: $inner", result.isJsonArray)
                    decoded.addAll(result.asJsonArray.map { decode(it.asJsonObject, descriptor, request.phase) })
                }
            }
            return read { compare(label, category, phases.toList(), decoded, data, legacy.get()) }
        } finally {
            das.removeResponseListener(responseListener)
            das.removeRequestListener(requestListener)
            // Retain both error levels and null versus [] even if the handler or an assertion fails.
            for (request in requests) {
                log.info("SCOPE-DIAGNOSTIC $label request=${request.id} phase=${request.phase}" +
                    " inner=${request.inner} response=${responses[request.id] ?: "NO_RESPONSE"}")
            }
            // The extension is disposed with the fixture; no real provider was removed or masked.
        }
    }

    private fun decode(raw: JsonObject, descriptor: DartLspServerDescriptor, phase: Int): Decoded = read {
        val uri = requireNotNull(raw.get("uri") ?: raw.get("targetUri")).asString
        val range = (raw.get("range") ?: raw.get("targetSelectionRange")?.takeUnless(JsonElement::isJsonNull)
                     ?: raw.get("targetRange"))?.takeUnless(JsonElement::isJsonNull)?.asJsonObject
        val file = descriptor.findFileByUri(uri)
        val psi = file?.let { PsiManager.getInstance(project).findFile(it) }
        val document = file?.let { FileDocumentManager.getInstance().getDocument(it) }
        val offset = range?.getAsJsonObject("start")?.let {
            document?.let { doc -> getOffsetInDocument(doc, Position(it.get("line").asInt, it.get("character").asInt)) }
        }
        // Production falls back to the PsiFile if a range/document cannot produce an offset.
        Decoded(raw, phase, file, psi, offset ?: psi?.textOffset,
                when { file == null -> "URI_UNMAPPED"; psi == null -> "PSI_MISSING"
                       offset == null -> "FILE_FALLBACK"; else -> "MAPPED" })
    }

    private fun compare(label: String, targetCategory: String, phases: List<Phase>, decoded: List<Decoded>,
                        data: GotoTargetHandler.GotoData, legacy: Int): Outcome {
        val mapped = decoded.filter { it.psi != null }
        val expected = mapped.filter { inScope(phases[it.phase].scope, it) }.map { it.key() }.toSet()
        // Only exact source identity is self-deduplicated, not a guessed same-file declaration.
        val selfCount = data.targets.count { it == data.source }
        val handlerKeys = data.targets.filter { it != data.source }.map {
            Key(requireNotNull(it.containingFile?.virtualFile).url, it.textOffset)
        }
        val actual = handlerKeys.toSet()
        val categoryTargets = mapped.filter { it.mapping == "MAPPED" && category(it.file) == targetCategory }
        val coverage = if (categoryTargets.isEmpty()) "NOT_EXERCISED" else "EXERCISED"
        val rejected = (mapped.map { it.key() }.toSet() - expected).sortedBy { it.toString() }
        val summary = "SCOPE-DIAGNOSTIC $label category=$targetCategory/$coverage raw=${decoded.size} mapped=${mapped.size}" +
            " in=${expected.sortedBy { it.toString() }} out=$rejected" +
            " handler=${handlerKeys.sortedBy { it.toString() }} self=$selfCount legacy=$legacy"
        log.info(summary)
        for (phase in phases) {
            log.info("SCOPE-DIAGNOSTIC phase=${phase.index} scope=${phase.scope.javaClass.name} source=${phase.description}")
            for (target in decoded) {
                ProgressManager.checkCanceled()
                log.info("SCOPE-DIAGNOSTIC phase=${phase.index} raw=${target.raw} mapping=${target.mapping}" +
                    " key=${target.keyOrNull()} membership=${category(target.file)} libraries=${target.file?.let(::libraries)}" +
                    " content=${target.file?.let { ProjectFileIndex.getInstance(project).isInContent(it) }}" +
                    " library=${target.file?.let { ProjectFileIndex.getInstance(project).isInLibrary(it) }}" +
                    " allowed=${if (target.psi == null) "unresolved" else inScope(phase.scope, target)}")
            }
        }
        assertEquals("$summary: no legacy hierarchy fallback", 0, legacy)
        assertEquals("$summary: exact resolved/filter-accepted set versus handler candidates", expected, actual)
        assertEquals("$summary: platform should deduplicate identical file/offset targets", actual.size, handlerKeys.size)
        // Cached collection phases may not send another wire request. Check their recorded scopes too.
        for (phase in phases) {
            assertEquals("$summary: phase ${phase.index} must agree, including cached phases", expected,
                         mapped.filter { inScope(phase.scope, it) }.map { it.key() }.toSet())
        }
        return Outcome(mapped.map { it.key() }.toSet(), actual)
    }

    private fun inScope(scope: SearchScope, target: Decoded): Boolean {
        val psi = requireNotNull(target.psi)
        return when (scope) {
            is LocalSearchScope -> scope.containsRange(psi, TextRange.from(requireNotNull(target.offset), 0))
            // Equivalent to PsiSearchScopeUtil for the file-parented synthetic implementation element.
            is GlobalSearchScope -> scope.contains(requireNotNull(psi.virtualFile))
            else -> error("Unexpected action scope type: ${scope.javaClass.name}")
        }
    }

    private fun libraries(file: VirtualFile): List<String> = ProjectFileIndex.getInstance(project)
        .getOrderEntriesForFile(file).filterIsInstance<LibraryOrderEntry>().mapNotNull { it.libraryName }.sorted()

    private fun category(file: VirtualFile?): String {
        if (file == null) return "unmapped"
        val index = ProjectFileIndex.getInstance(project)
        return when {
            index.isInContent(file) -> "content"
            DartSdk.DART_SDK_LIB_NAME in libraries(file) -> "sdk"
            DartPackagesLibraryType.DART_PACKAGES_LIBRARY_NAME in libraries(file) -> "package"
            index.isInLibrary(file) -> "other-library"
            else -> "external"
        }
    }

    private fun <T> read(action: () -> T): T = ReadAction.compute<T, RuntimeException> { action() }

    private data class Key(val url: String, val offset: Int)
    private data class Outcome(val rawKeys: Set<Key>, val candidates: Set<Key>)
    private data class Phase(val index: Int, val scope: SearchScope, val source: PsiElement, val description: String)
    private data class Request(val id: String, val phase: Int, val inner: JsonObject)
    private data class Decoded(val raw: JsonObject, val phase: Int, val file: VirtualFile?, val psi: PsiFile?,
                               val offset: Int?, val mapping: String) {
        fun keyOrNull(): Key? = file?.let { f -> offset?.let { Key(f.url, it) } }
        fun key(): Key = requireNotNull(keyOrNull())
    }

    companion object {
        private val log = Logger.getInstance(DartLspImplementationScopeDiagnosticTest::class.java)
        private const val fixtureClasses = "abstract class Base {}\nclass Concrete implements Base {}\n"
    }
}
