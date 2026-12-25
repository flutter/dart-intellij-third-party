/*
 * Copyright 2026 The Chromium Authors. All rights reserved.
 * Use of this source code is governed by a BSD-style license that can be
 * found in the LICENSE file.
 */
package com.jetbrains.lang.dart.ide.structure

import com.intellij.ide.structureView.FileEditorPositionListener
import com.intellij.ide.structureView.ModelListener
import com.intellij.ide.structureView.StructureViewFactory
import com.intellij.ide.structureView.StructureViewModel
import com.intellij.ide.structureView.StructureViewTreeElement
import com.intellij.ide.structureView.TreeBasedStructureViewBuilder
import com.intellij.ide.structureView.impl.StructureViewFactoryImpl
import com.intellij.ide.structureView.newStructureView.StructureViewComponent
import com.intellij.ide.util.treeView.smartTree.Filter
import com.intellij.ide.util.treeView.smartTree.Grouper
import com.intellij.ide.util.treeView.smartTree.Sorter
import com.intellij.navigation.ItemPresentation
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.impl.NonBlockingReadActionImpl
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.dartlsp.api.Lsp4jServer
import com.intellij.platform.dartlsp.api.LspCommunicationChannel
import com.intellij.platform.dartlsp.api.LspServerDescriptor
import com.intellij.platform.dartlsp.api.LspServerManager
import com.intellij.platform.dartlsp.api.LspServerState
import com.intellij.platform.dartlsp.impl.LspServerImpl
import com.intellij.platform.dartlsp.impl.LspServerManagerImpl
import com.intellij.psi.PsiFile
import com.intellij.testFramework.PlatformTestUtil
import com.jetbrains.lang.dart.DartCodeInsightFixtureTestCase
import com.jetbrains.lang.dart.lsp.DartLspServerDescriptor
import com.jetbrains.lang.dart.lsp.DartLspServerSupportProvider
import com.jetbrains.lang.dart.sdk.DartConfigurable
import org.eclipse.lsp4j.DidChangeConfigurationParams
import org.eclipse.lsp4j.DidChangeTextDocumentParams
import org.eclipse.lsp4j.DidChangeWatchedFilesParams
import org.eclipse.lsp4j.DidCloseTextDocumentParams
import org.eclipse.lsp4j.DidOpenTextDocumentParams
import org.eclipse.lsp4j.DidSaveTextDocumentParams
import org.eclipse.lsp4j.DocumentSymbol
import org.eclipse.lsp4j.DocumentSymbolParams
import org.eclipse.lsp4j.InitializeParams
import org.eclipse.lsp4j.InitializeResult
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.Range
import org.eclipse.lsp4j.ServerCapabilities
import org.eclipse.lsp4j.SymbolInformation
import org.eclipse.lsp4j.SymbolKind
import org.eclipse.lsp4j.jsonrpc.Launcher
import org.eclipse.lsp4j.jsonrpc.messages.Either
import org.eclipse.lsp4j.services.LanguageClient
import org.eclipse.lsp4j.services.TextDocumentService
import org.eclipse.lsp4j.services.WorkspaceService
import org.jetbrains.concurrency.AsyncPromise
import org.jetbrains.concurrency.Promise
import java.awt.event.HierarchyEvent
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Callable
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.Future
import javax.swing.Icon
import javax.swing.tree.TreePath

class DartStructureViewFactoryTest : DartCodeInsightFixtureTestCase() {

  private var previousAutoscrollFromSource: Boolean = false

  override fun setUp() {
    super.setUp()
    val factory = StructureViewFactory.getInstance(project) as? StructureViewFactoryImpl
    if (factory != null) {
      previousAutoscrollFromSource = factory.state.AUTOSCROLL_FROM_SOURCE
    }
  }

  override fun tearDown() {
    try {
      val factory = StructureViewFactory.getInstance(project) as? StructureViewFactoryImpl
      if (factory != null) {
        factory.state.AUTOSCROLL_FROM_SOURCE = previousAutoscrollFromSource
      }
      DartConfigurable.setExperimentalLspFeaturesEnabled(project, false)
    }
    finally {
      super.tearDown()
    }
  }

  fun testLegacyBuilderIsTreeBasedAndHidesRootNode() {
    DartConfigurable.setExperimentalLspFeaturesEnabled(project, false)
    val psiFile = myFixture.addFileToProject("lib/sample.dart", "int calculate() => 42;")

    val builder = DartStructureViewFactory().getStructureViewBuilder(psiFile)
    assertTrue("Expected TreeBasedStructureViewBuilder in legacy mode", builder is TreeBasedStructureViewBuilder)
    val treeBuilder = builder as TreeBasedStructureViewBuilder
    assertFalse("Root node should be hidden", treeBuilder.isRootNodeShown)

    val model = treeBuilder.createStructureViewModel(null)
    try {
      assertTrue("Expected DartStructureViewModel in legacy mode", model is DartStructureViewModel)
    }
    finally {
      Disposer.dispose(model)
    }
  }

  fun testLspBuilderProvidesAlphaSorterAndSortsSymbolsAlphabetically() {
    DartConfigurable.setExperimentalLspFeaturesEnabled(project, true)
    val symbols = listOf(
      functionSymbol("zebra", 0),
      functionSymbol("alpha", 1),
      functionSymbol("Middle", 2),
    )
    DocumentSymbolSession(symbols).use { session ->
      session.connect()
      val psiFile = session.openFile("void zebra() {}\nvoid alpha() {}\nvoid Middle() {}\n")
      val builder = DartStructureViewFactory().getStructureViewBuilder(psiFile)
      assertTrue("Expected TreeBasedStructureViewBuilder in LSP mode", builder is TreeBasedStructureViewBuilder)
      val model = (builder as TreeBasedStructureViewBuilder).createStructureViewModel(myFixture.editor)
      try {
        assertFalse("Expected LSP structure view model, not legacy", model is DartStructureViewModel)
        assertEquals(listOf(Sorter.ALPHA_SORTER), model.sorters.toList())
        val children = loadChildrenOffEdt(model)
        assertEquals(listOf("zebra", "alpha", "Middle"), children.map { it.presentation.presentableText })
        @Suppress("UNCHECKED_CAST")
        val comparator = model.sorters.single().comparator as Comparator<Any>
        val sorted = children.sortedWith(comparator)
        assertEquals(listOf("alpha", "Middle", "zebra"), sorted.map { it.presentation.presentableText })
      }
      finally {
        Disposer.dispose(model)
      }
    }
  }

  fun testSelectsCurrentElementWhenComponentBecomesShowing() {
    setAutoscrollFromSource(true)
    val model = FakeStructureViewModel(currentElement = "calculateSymbol")
    val component = RecordingStructureViewComponent(model)
    try {
      // Initially not showing during construction (mirrors StructureViewWrapperImpl.rebuildImpl)
      component.showing = false
      DartStructureViewFactory.configureAutoScrollFromSource(component, project)
      drainAsyncTasks()
      assertTrue("Should not select while component is not showing", component.selectedElements.isEmpty())

      // Simulate ContentManager.addContent attaching component to tool window hierarchy
      component.showing = true
      fireShowingChanged(component)
      drainAsyncTasks()

      assertEquals(listOf("calculateSymbol" to false), component.selectedElements)
    }
    finally {
      Disposer.dispose(component)
      Disposer.dispose(model)
    }
  }

  fun testDoesNotSelectWhenAutoscrollFromSourceIsDisabled() {
    setAutoscrollFromSource(false)
    val model = FakeStructureViewModel(currentElement = "calculateSymbol")
    val component = RecordingStructureViewComponent(model)
    try {
      component.showing = false
      DartStructureViewFactory.configureAutoScrollFromSource(component, project)

      component.showing = true
      fireShowingChanged(component)
      drainAsyncTasks()

      assertTrue(
        "Should not auto-select when AUTOSCROLL_FROM_SOURCE is disabled",
        component.selectedElements.isEmpty()
      )
    }
    finally {
      Disposer.dispose(component)
      Disposer.dispose(model)
    }
  }

  fun testReShowingComponentReTriggersSelection() {
    setAutoscrollFromSource(true)
    val model = FakeStructureViewModel(currentElement = "firstSymbol")
    val component = RecordingStructureViewComponent(model)
    try {
      component.showing = true
      DartStructureViewFactory.configureAutoScrollFromSource(component, project)
      drainAsyncTasks()
      assertEquals(listOf("firstSymbol" to false), component.selectedElements)

      // Hide and re-show tool window after caret moved to secondSymbol
      component.showing = false
      fireShowingChanged(component)
      model.currentElement = "secondSymbol"
      component.showing = true
      fireShowingChanged(component)
      drainAsyncTasks()

      assertEquals(
        listOf("firstSymbol" to false, "secondSymbol" to false),
        component.selectedElements
      )
    }
    finally {
      Disposer.dispose(component)
      Disposer.dispose(model)
    }
  }

  fun testListenersRemovedOnComponentDispose() {
    setAutoscrollFromSource(true)
    val model = FakeStructureViewModel(currentElement = null)
    val component = RecordingStructureViewComponent(model)
    val initialListenerCount = component.hierarchyListeners.size
    DartStructureViewFactory.configureAutoScrollFromSource(component, project)
    assertEquals("HierarchyListener should be registered", initialListenerCount + 1, component.hierarchyListeners.size)

    Disposer.dispose(component)
    Disposer.dispose(model)
    assertEquals("HierarchyListener should be removed upon component disposal", initialListenerCount, component.hierarchyListeners.size)
  }

  private fun setAutoscrollFromSource(enabled: Boolean) {
    val factory = StructureViewFactory.getInstance(project) as StructureViewFactoryImpl
    factory.state.AUTOSCROLL_FROM_SOURCE = enabled
  }

  private fun fireShowingChanged(component: StructureViewComponent) {
    val event = HierarchyEvent(
      component,
      HierarchyEvent.HIERARCHY_CHANGED,
      component,
      component.parent,
      HierarchyEvent.SHOWING_CHANGED.toLong()
    )
    for (listener in component.hierarchyListeners) {
      listener.hierarchyChanged(event)
    }
  }

  private fun drainAsyncTasks() {
    NonBlockingReadActionImpl.waitForAsyncTaskCompletion()
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    NonBlockingReadActionImpl.waitForAsyncTaskCompletion()
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
  }

  private inner class RecordingStructureViewComponent(
    model: StructureViewModel,
  ) : StructureViewComponent(null, model, project, false) {
    var showing: Boolean = false
    val selectedElements = CopyOnWriteArrayList<Pair<Any?, Boolean>>()

    override fun isShowing(): Boolean = showing

    override fun select(element: Any?, requestFocus: Boolean): Promise<TreePath> {
      selectedElements.add(element to requestFocus)
      return AsyncPromise<TreePath>().apply { setResult(null) }
    }
  }

  private class FakeStructureViewModel(
    @Volatile var currentElement: Any?,
  ) : StructureViewModel {

    override fun getCurrentEditorElement(): Any? = currentElement

    override fun addEditorPositionListener(listener: FileEditorPositionListener) {}

    override fun removeEditorPositionListener(listener: FileEditorPositionListener) {}

    override fun addModelListener(modelListener: ModelListener) { }

    override fun removeModelListener(modelListener: ModelListener) { }

    override fun getRoot(): StructureViewTreeElement = object : StructureViewTreeElement {
      override fun getValue(): Any = "root"
      override fun getPresentation(): ItemPresentation = object : ItemPresentation {
        override fun getPresentableText(): String = "root"
        override fun getIcon(unused: Boolean): Icon? = null
      }
      override fun getChildren(): Array<StructureViewTreeElement> = emptyArray()
      override fun navigate(requestFocus: Boolean) {}
      override fun canNavigate(): Boolean = false
      override fun canNavigateToSource(): Boolean = false
    }

    override fun getGroupers(): Array<Grouper> = Grouper.EMPTY_ARRAY

    override fun getSorters(): Array<Sorter> = Sorter.EMPTY_ARRAY

    override fun getFilters(): Array<Filter> = Filter.EMPTY_ARRAY

    override fun shouldEnterElement(element: Any?): Boolean = false

    override fun dispose() {}
  }

  private fun functionSymbol(name: String, line: Int): DocumentSymbol {
    val range = Range(Position(line, 0), Position(line, 5 + name.length + 5))
    val selectionRange = Range(Position(line, 5), Position(line, 5 + name.length))
    return DocumentSymbol(name, SymbolKind.Function, range, selectionRange)
  }

  private fun loadChildrenOffEdt(model: StructureViewModel) =
    ApplicationManager.getApplication().executeOnPooledThread(Callable { model.root.children }).let { future ->
      waitFor("Document symbols loaded") { future.isDone }
      future.get()
    }

  private fun waitFor(description: String, condition: () -> Boolean) {
    PlatformTestUtil.waitWithEventsDispatching(description, condition, 10)
  }

  private inner class DocumentSymbolSession(
    private val symbols: List<DocumentSymbol>,
  ) : AutoCloseable {
    private val listener = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
    private val executor = Executors.newCachedThreadPool()
    private val manager = LspServerManager.getInstance(project)
    private var socket: Socket? = null
    private var listening: Future<Void>? = null
    private var source: VirtualFile? = null

    fun connect() {
      val accepted = ApplicationManager.getApplication().executeOnPooledThread(Callable { listener.accept() })
      manager.ensureServerStarted(DartLspServerSupportProvider::class.java, createDescriptor())
      waitFor("Socket accepted") { accepted.isDone }
      val connected = accepted.get().also { socket = it }
      val launcher = Launcher.Builder<LanguageClient>()
        .setLocalService(createEndpoint())
        .setRemoteInterface(LanguageClient::class.java)
        .setInput(connected.getInputStream())
        .setOutput(connected.getOutputStream())
        .setExecutorService(executor)
        .create()
      listening = launcher.startListening()
      waitFor("Running server") {
        manager.getServersForProvider(DartLspServerSupportProvider::class.java)
          .any { it.state == LspServerState.Running }
      }
    }

    fun openFile(text: String): PsiFile {
      val psiFile = myFixture.configureByText("sample.dart", text)
      val virtualFile = psiFile.virtualFile.also { source = it }
      manager.getServersForProvider(DartLspServerSupportProvider::class.java).forEach {
        (it as LspServerImpl).documentSyncManager.openForOpenedOrUnsavedFiles()
      }
      NonBlockingReadActionImpl.waitForAsyncTaskCompletion()
      waitFor("Source opened by LSP") {
        LspServerManagerImpl.getInstanceImpl(project).getServersWithThisFileOpen(virtualFile).isNotEmpty()
      }
      return psiFile
    }

    private fun createDescriptor() = object : LspServerDescriptor(project, "Structure view test") {
      override val lspCustomization = DartLspServerDescriptor(project).lspCustomization
      override val lspCommunicationChannel = LspCommunicationChannel.Socket(listener.localPort, startProcess = false)
      override fun isSupportedFile(file: VirtualFile) = file.extension == "dart"
      override fun getFileUri(file: VirtualFile) = file.url
      override fun findFileByUri(fileUri: String) = source?.takeIf { it.url == fileUri }
    }

    private fun createEndpoint() = object : Lsp4jServer, TextDocumentService, WorkspaceService {
      override fun documentSymbol(
        params: DocumentSymbolParams,
      ): CompletableFuture<List<Either<SymbolInformation, DocumentSymbol>>> =
        CompletableFuture.completedFuture(symbols.map { Either.forRight<SymbolInformation, DocumentSymbol>(it) })

      override fun initialize(params: InitializeParams) = CompletableFuture.completedFuture(
        InitializeResult(ServerCapabilities().apply { setDocumentSymbolProvider(true) })
      )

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

    override fun close() {
      try {
        NonBlockingReadActionImpl.waitForAsyncTaskCompletion()
        manager.stopServers(DartLspServerSupportProvider::class.java)
        waitFor("Stopped server") {
          manager.getServersForProvider(DartLspServerSupportProvider::class.java)
            .none { it.state == LspServerState.Running }
        }
      }
      finally {
        socket?.close()
        listener.close()
        listening?.let { waitFor("Listener stopped") { it.isDone } }
        executor.shutdownNow()
        waitFor("Executor stopped") { executor.isTerminated }
      }
    }
  }
}
