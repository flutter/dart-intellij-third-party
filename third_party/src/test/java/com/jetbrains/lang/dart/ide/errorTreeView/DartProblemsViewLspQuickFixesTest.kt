/*
 * Copyright 2026 The Chromium Authors. All rights reserved.
 * Use of this source code is governed by the Apache 2.0 license that can be
 * found in the LICENSE file.
 */
package com.jetbrains.lang.dart.ide.errorTreeView

import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.ide.util.PropertiesComponent
import com.intellij.openapi.actionSystem.ActionGroup
import com.intellij.openapi.actionSystem.ActionUiKind
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.actionSystem.Separator
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.command.undo.UndoManager
import com.intellij.openapi.editor.Document
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Computable
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.platform.dartlsp.api.Lsp4jServer
import com.intellij.platform.dartlsp.api.LspServer
import com.intellij.platform.dartlsp.api.LspServerDescriptor
import com.intellij.platform.dartlsp.api.LspServerManager
import com.intellij.platform.dartlsp.api.LspServerState
import com.intellij.platform.dartlsp.api.LspServerSupportProvider
import com.intellij.platform.dartlsp.api.ProjectWideLspServerDescriptor
import com.intellij.platform.dartlsp.api.customization.LspCommandsCustomizer
import com.intellij.platform.dartlsp.api.customization.LspCommandsSupport
import com.intellij.platform.dartlsp.api.customization.LspCustomization
import com.jetbrains.lang.dart.DartCodeInsightFixtureTestCase
import com.jetbrains.lang.dart.analytics.Analytics
import com.jetbrains.lang.dart.analytics.AnalyticsData
import com.jetbrains.lang.dart.analyzer.DartAnalysisServerService
import com.jetbrains.lang.dart.lsp.DartLspServerSupportProvider
import com.jetbrains.lang.dart.sdk.DartConfigurable
import com.jetbrains.lang.dart.sdk.DartSdk
import org.dartlang.analysis.server.protocol.AnalysisError
import org.dartlang.analysis.server.protocol.Location
import org.eclipse.lsp4j.CodeAction
import org.eclipse.lsp4j.CodeActionDisabled
import org.eclipse.lsp4j.CodeActionKind
import org.eclipse.lsp4j.CodeActionOptions
import org.eclipse.lsp4j.CodeActionParams
import org.eclipse.lsp4j.CodeActionTriggerKind
import org.eclipse.lsp4j.Command
import org.eclipse.lsp4j.Diagnostic
import org.eclipse.lsp4j.ExecuteCommandParams
import org.eclipse.lsp4j.InitializeResult
import org.eclipse.lsp4j.VersionedTextDocumentIdentifier
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.Range
import org.eclipse.lsp4j.ServerCapabilities
import org.eclipse.lsp4j.TextDocumentEdit
import org.eclipse.lsp4j.TextDocumentIdentifier
import org.eclipse.lsp4j.TextEdit
import org.eclipse.lsp4j.WorkspaceEdit
import org.eclipse.lsp4j.jsonrpc.messages.Either
import org.eclipse.lsp4j.services.TextDocumentService
import org.eclipse.lsp4j.services.WorkspaceService
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

class DartProblemsViewLspQuickFixesTest : DartCodeInsightFixtureTestCase() {

  override fun tearDown() {
    try {
      val editorManager = FileEditorManager.getInstance(project)
      for (openFile in editorManager.openFiles) {
        editorManager.closeFile(openFile)
      }
      PropertiesComponent.getInstance(project).unsetValue("dart.lsp.experimental.enabled")
    } catch (e: Throwable) {
      addSuppressedException(e)
    } finally {
      super.tearDown()
    }
  }

  fun testToLspRangeConvertsOneBasedAndHandlesMissingOrInvertedEnds() {
    val full = DartProblemsViewLspQuickFixes.toLspRange(Location("/a.dart", 0, 5, 3, 5, 4, 10))
    assertEquals(Range(Position(2, 4), Position(3, 9)), full)

    val noEnd = DartProblemsViewLspQuickFixes.toLspRange(Location("/a.dart", 0, 0, 2, 3, null, null))
    assertEquals(Range(Position(1, 2), Position(1, 2)), noEnd)

    val clamped = DartProblemsViewLspQuickFixes.toLspRange(Location("/a.dart", 0, 0, 0, 0, 0, 0))
    assertEquals(Range(Position(0, 0), Position(0, 0)), clamped)

    val inverted = DartProblemsViewLspQuickFixes.toLspRange(Location("/a.dart", 0, 0, 5, 8, 5, 2))
    assertEquals(Range(Position(4, 7), Position(4, 7)), inverted)
  }

  fun testActionGroupRunsOnBgtSendsQuickFixRequestAndFiltersResults() {
    val psiFile = myFixture.addFileToProject("main.dart", "import 'dart:math';\nvoid main() {}\n")
    val file = psiFile.virtualFile
    var capturedParams: CodeActionParams? = null
    var capturedTimeout: Int? = null
    val server = createFakeLspServer(
      onCodeAction = { params, timeoutMs ->
        capturedParams = params
        capturedTimeout = timeoutMs
        listOf(
          Either.forRight(codeAction("Remove unused import", "quickfix.remove.unusedImport", "unused_import")),
          Either.forRight(codeAction("Generic quick fix", CodeActionKind.QuickFix)),
          Either.forRight(codeAction("Different diagnostic fix", CodeActionKind.QuickFix, "dead_code")),
          Either.forRight(codeAction("Disabled fix", CodeActionKind.QuickFix, "unused_import").apply {
            disabled = CodeActionDisabled("not applicable")
          }),
          Either.forRight(codeAction("Organize imports", CodeActionKind.SourceOrganizeImports, "unused_import")),
          Either.forRight(codeAction("Numeric diagnostic fix", CodeActionKind.QuickFix).apply {
            diagnostics = listOf(Diagnostic().apply { code = Either.forRight(42) })
          }),
        )
      },
    )

    val group = DartProblemsViewLspQuickFixes.createActionGroup(
      project = project,
      file = file,
      location = Location(file.path, 0, 19, 1, 1, 1, 20),
      problemCode = "unused_import",
      serverProvider = { _, _ -> server },
    )
    assertEquals(ActionUpdateThread.BGT, group.actionUpdateThread)

    val children = group.getChildren(null)
    val params = checkNotNull(capturedParams) { "Expected textDocument/codeAction to be sent" }
    assertEquals(file.url, params.textDocument.uri)
    assertEquals(Range(Position(0, 0), Position(0, 19)), params.range)
    assertEquals(listOf(CodeActionKind.QuickFix), params.context.only)
    assertEquals(CodeActionTriggerKind.Invoked, params.context.triggerKind)
    assertEquals(DartProblemsViewLspQuickFixes.DEFAULT_TIMEOUT_MS, capturedTimeout)

    assertEquals(3, children.size)
    assertTrue("First child must be a separator", children[0] is Separator)
    assertEquals("Remove unused import", children[1].templateText)
    assertEquals("Generic quick fix", children[2].templateText)
    assertEquals(ActionUpdateThread.BGT, children[1].actionUpdateThread)
  }

  fun testActionGroupReturnsEmptyWhenServerReturnsNullOrNoMatches() {
    val file = myFixture.addFileToProject("empty.dart", "void main() {}\n").virtualFile
    val nullServer = createFakeLspServer(onCodeAction = { _, _ -> null })
    val nullGroup = DartProblemsViewLspQuickFixes.createActionGroup(
      project = project,
      file = file,
      location = Location(file.path, 0, 1, 1, 1, 1, 2),
      problemCode = "unused_import",
      serverProvider = { _, _ -> nullServer },
    )
    assertEmpty(nullGroup.getChildren(null))

    val noMatchServer = createFakeLspServer(onCodeAction = { _, _ ->
      listOf(Either.forRight(codeAction("Other fix", CodeActionKind.QuickFix, "other_code")))
    })
    val noMatchGroup = DartProblemsViewLspQuickFixes.createActionGroup(
      project = project,
      file = file,
      location = Location(file.path, 0, 1, 1, 1, 1, 2),
      problemCode = "unused_import",
      serverProvider = { _, _ -> noMatchServer },
    )
    assertEmpty(noMatchGroup.getChildren(null))
  }

  fun testClosedFileQuickFixAppliesWorkspaceEditOpensFileAndReportsAnalytics() {
    val file = myFixture.addFileToProject("closed.dart", "import 'dart:math';\nvoid main() {}\n").virtualFile
    assertFalse("File must start closed", FileEditorManager.getInstance(project).isFileOpen(file))

    val fixEdit = WorkspaceEdit(
      listOf(
        Either.forLeft(
          TextDocumentEdit(
            VersionedTextDocumentIdentifier(file.url, null),
            listOf(TextEdit(Range(Position(0, 0), Position(1, 0)), "")),
          ),
        ),
      ),
    )
    val server = createFakeLspServer(onCodeAction = { _, _ ->
      listOf(
        Either.forRight(
          codeAction("Remove unused import", "quickfix.remove.unusedImport", "unused_import").apply {
            edit = fixEdit
          },
        ),
      )
    })

    val group = DartProblemsViewLspQuickFixes.createActionGroup(
      project = project,
      file = file,
      location = Location(file.path, 0, 19, 1, 1, 1, 20),
      problemCode = "unused_import",
      serverProvider = { _, _ -> server },
    )
    val action = group.getChildren(null)[1]
    val events = clickAction(action)

    val document = requireNotNull(FileDocumentManager.getInstance().getDocument(file))
    assertEquals("void main() {}\n", document.text)
    assertTrue("Clicking quick fix should open the closed file", FileEditorManager.getInstance(project).isFileOpen(file))
    val editor = requireNotNull(FileEditorManager.getInstance(project).getSelectedEditor(file))
    assertTrue("Quick fix edit should be undoable inside a command", UndoManager.getInstance(project).isUndoAvailable(editor))

    val event = assertOneElement(events)
    assertEquals(DartProblemsViewPanel.APPLY_FIX_ACTION_ID, event.id)
    assertEquals("action", event.data["type"])
  }

  fun testUnresolvedQuickFixResolvesBeforeApplying() {
    val file = myFixture.addFileToProject("resolve.dart", "var x = 1;\n").virtualFile
    var resolveCalled = false
    val server = createFakeLspServer(
      resolveProvider = true,
      onCodeAction = { _, _ ->
        listOf(Either.forRight(codeAction("Replace with final", CodeActionKind.QuickFix, "prefer_final_locals")))
      },
      onResolveCodeAction = { action ->
        resolveCalled = true
        CodeAction(action.title).apply {
          kind = action.kind
          edit = WorkspaceEdit(mapOf(file.url to listOf(TextEdit(Range(Position(0, 0), Position(0, 3)), "final"))))
        }
      },
    )

    val group = DartProblemsViewLspQuickFixes.createActionGroup(
      project = project,
      file = file,
      location = Location(file.path, 0, 3, 1, 1, 1, 4),
      problemCode = "prefer_final_locals",
      serverProvider = { _, _ -> server },
    )
    val action = group.getChildren(null)[1]
    assertFalse("codeAction/resolve must wait until the user clicks the fix", resolveCalled)

    val events = clickAction(action)
    assertTrue("codeAction/resolve should have been called on click", resolveCalled)
    assertEquals("final x = 1;\n", FileDocumentManager.getInstance().getDocument(file)?.text)
    assertEquals(DartProblemsViewPanel.APPLY_FIX_ACTION_ID, assertOneElement(events).id)
  }

  fun testCommandOnlyQuickFixExecutesCommandAndReportsAnalytics() {
    val file = myFixture.addFileToProject("cmd.dart", "void main() {}\n").virtualFile
    var executedCommand: ExecuteCommandParams? = null
    val server = createFakeLspServer(
      onCodeAction = { _, _ ->
        listOf(
          Either.forRight(
            codeAction("Run fix command", CodeActionKind.QuickFix, "some_code").apply {
              command = Command("Run fix command", "edit.fixAll", listOf(file.url))
            },
          ),
        )
      },
      onExecuteCommand = { executedCommand = it },
    )

    val group = DartProblemsViewLspQuickFixes.createActionGroup(
      project = project,
      file = file,
      location = Location(file.path, 0, 4, 1, 1, 1, 5),
      problemCode = "some_code",
      serverProvider = { _, _ -> server },
    )
    val events = clickAction(group.getChildren(null)[1])
    val params = checkNotNull(executedCommand) { "Expected workspace/executeCommand to be sent" }
    assertEquals("edit.fixAll", params.command)
    assertEquals(listOf(file.url), params.arguments)
    assertEquals(DartProblemsViewPanel.APPLY_FIX_ACTION_ID, assertOneElement(events).id)
  }

  fun testStaleDocumentVersionIsIgnoredWithoutNavigatingOrReportingAnalytics() {
    val file = myFixture.addFileToProject("stale.dart", "var x = 1;\n").virtualFile
    val staleEdit = WorkspaceEdit(
      listOf(
        Either.forLeft(
          TextDocumentEdit(
            VersionedTextDocumentIdentifier(file.url, 99),
            listOf(TextEdit(Range(Position(0, 0), Position(0, 3)), "final")),
          ),
        ),
      ),
    )
    val server = createFakeLspServer(
      documentVersion = 1,
      onCodeAction = { _, _ ->
        listOf(
          Either.forRight(
            codeAction("Replace with final", CodeActionKind.QuickFix, "prefer_final_locals").apply {
              edit = staleEdit
            },
          ),
        )
      },
    )

    val group = DartProblemsViewLspQuickFixes.createActionGroup(
      project = project,
      file = file,
      location = Location(file.path, 0, 3, 1, 1, 1, 4),
      problemCode = "prefer_final_locals",
      serverProvider = { _, _ -> server },
    )
    val events = clickAction(group.getChildren(null)[1])
    assertEquals("var x = 1;\n", FileDocumentManager.getInstance().getDocument(file)?.text)
    assertFalse("Stale fix must not open the file", FileEditorManager.getInstance(project).isFileOpen(file))
    assertEmpty(events)
  }

  fun testFindRunningServerSelectsRunningServerSupportingFile() {
    val file = myFixture.addFileToProject("app.dart", "void main() {}\n").virtualFile
    val startingServer = createFakeLspServer(state = LspServerState.Initializing, supportedFile = true)
    val unsupportedServer = createFakeLspServer(state = LspServerState.Running, supportedFile = false)
    val runningServer = createFakeLspServer(state = LspServerState.Running, supportedFile = true)

    val manager = Proxy.newProxyInstance(
      LspServerManager::class.java.classLoader,
      arrayOf(LspServerManager::class.java),
    ) { _, method, args ->
      if (method.name == "getServersForProvider" && args?.getOrNull(0) == DartLspServerSupportProvider::class.java) {
        listOf(startingServer, unsupportedServer, runningServer)
      } else {
        null
      }
    } as LspServerManager

    val projectProxy = Proxy.newProxyInstance(
      Project::class.java.classLoader,
      arrayOf(Project::class.java),
    ) { _, method, args ->
      try {
        when (method.name) {
          "getService" -> if (args?.getOrNull(0) == LspServerManager::class.java) manager else method.invoke(project, *(args ?: emptyArray()))
          "isDefault" -> false
          "isDisposed" -> false
          else -> method.invoke(project, *(args ?: emptyArray()))
        }
      } catch (e: InvocationTargetException) {
        throw e.targetException
      }
    } as Project

    assertSame(runningServer, DartProblemsViewLspQuickFixes.findRunningServer(projectProxy, file))
  }

  fun testPanelAddsLspActionGroupOnlyWhenLspCodeActionsEnabled() {
    val file = myFixture.addFileToProject("gated.dart", "void main() {}\n").virtualFile
    val error = AnalysisError(
      "ERROR",
      "COMPILE_TIME_ERROR",
      Location(file.path, 0, 4, 1, 1, 1, 5),
      "Error",
      null,
      "some_code",
      null,
      null,
      false,
    )
    // DartProblem resolves via DartFileInfo (LocalFileSystem); override getFile() for the in-memory temp:/// fixture file.
    val problemWithFile = ApplicationManager.getApplication().executeOnPooledThread<DartProblem> {
      ApplicationManager.getApplication().runReadAction(Computable {
        object : DartProblem(project, error) {
          override fun getFile(): VirtualFile = file
        }
      })
    }.get(10, TimeUnit.SECONDS)
    val panel = DartProblemsViewPanel(project, DartProblemsPresentationHelper(project))
    val sdk = requireNotNull(DartSdk.getDartSdk(project))
    val versionField = DartSdk::class.java.getDeclaredField("myVersion").apply { isAccessible = true }
    val originalVersion = sdk.version
    try {
      versionField.set(sdk, DartAnalysisServerService.MIN_LSP_CODE_ACTIONS_SDK_VERSION)

      DartConfigurable.setExperimentalLspFeaturesEnabled(project, false)
      val legacyGroup = DefaultActionGroup()
      panel.addQuickFixActions(legacyGroup, problemWithFile)
      assertEquals(0, legacyGroup.childrenCount)

      DartConfigurable.setExperimentalLspFeaturesEnabled(project, true)
      assertTrue(DartConfigurable.isLspCodeActionsEnabled(project))
      val lspGroup = DefaultActionGroup()
      panel.addQuickFixActions(lspGroup, problemWithFile)
      val child = assertOneElement(lspGroup.childActionsOrStubs)
      assertTrue("Expected dynamic LSP ActionGroup", child is ActionGroup)
      assertEquals(ActionUpdateThread.BGT, child.actionUpdateThread)
    } finally {
      versionField.set(sdk, originalVersion)
    }
    assertEquals(1, problemWithFile.location.startLine)
  }

  private fun clickAction(action: AnAction): List<AnalyticsData> {
    val event = AnActionEvent.createEvent(
      action,
      SimpleDataContext.getSimpleContext(CommonDataKeys.PROJECT, project),
      null,
      "DartProblemsView",
      ActionUiKind.NONE,
      null,
    )
    val events = mutableListOf<AnalyticsData>()
    Analytics.withReportObserver(events::add) { action.actionPerformed(event) }
    return events
  }

  private fun codeAction(title: String, kind: String, diagnosticCode: String? = null): CodeAction =
    CodeAction(title).apply {
      this.kind = kind
      if (diagnosticCode != null) {
        diagnostics = listOf(Diagnostic().apply { code = Either.forLeft(diagnosticCode) })
      }
    }

  private fun createFakeLspServer(
    state: LspServerState = LspServerState.Running,
    supportedFile: Boolean = true,
    resolveProvider: Boolean = false,
    documentVersion: Int = 1,
    onCodeAction: (CodeActionParams, Int) -> List<Either<Command, CodeAction>>? = { _, _ -> emptyList() },
    onResolveCodeAction: (CodeAction) -> CodeAction = { it },
    onExecuteCommand: (ExecuteCommandParams) -> Unit = {},
  ): LspServer {
    var currentTimeout = DartProblemsViewLspQuickFixes.DEFAULT_TIMEOUT_MS
    val textDocumentService = Proxy.newProxyInstance(
      TextDocumentService::class.java.classLoader,
      arrayOf(TextDocumentService::class.java),
    ) { _, method, args ->
      when (method.name) {
        "codeAction" -> CompletableFuture.completedFuture(onCodeAction(args[0] as CodeActionParams, currentTimeout))
        "resolveCodeAction" -> CompletableFuture.completedFuture(onResolveCodeAction(args[0] as CodeAction))
        else -> null
      }
    } as TextDocumentService

    val workspaceService = Proxy.newProxyInstance(
      WorkspaceService::class.java.classLoader,
      arrayOf(WorkspaceService::class.java),
    ) { _, method, args ->
      if (method.name == "executeCommand") {
        onExecuteCommand(args[0] as ExecuteCommandParams)
        CompletableFuture.completedFuture(null)
      } else {
        null
      }
    } as WorkspaceService

    val lsp4jServer = Proxy.newProxyInstance(
      Lsp4jServer::class.java.classLoader,
      arrayOf(Lsp4jServer::class.java),
    ) { _, method, _ ->
      when (method.name) {
        "getTextDocumentService" -> textDocumentService
        "getWorkspaceService" -> workspaceService
        else -> null
      }
    } as Lsp4jServer

    val serverDescriptor = object : ProjectWideLspServerDescriptor(project, "Test Dart LSP") {
      override fun isSupportedFile(file: VirtualFile): Boolean = supportedFile
      override fun createCommandLine(): GeneralCommandLine = GeneralCommandLine("dart")
      override fun getFileUri(file: VirtualFile): String = file.url
      override fun findFileByUri(fileUri: String): VirtualFile? = VirtualFileManager.getInstance().findFileByUrl(fileUri)
      override val lspCustomization: LspCustomization = object : LspCustomization() {
        override val commandsCustomizer: LspCommandsCustomizer = LspCommandsSupport()
      }
    }

    val capabilities = ServerCapabilities().apply {
      setCodeActionProvider(CodeActionOptions().apply { this.resolveProvider = resolveProvider })
    }

    return object : LspServer {
      override val providerClass: Class<out LspServerSupportProvider> = DartLspServerSupportProvider::class.java
      override val project: Project = this@DartProblemsViewLspQuickFixesTest.project
      override val descriptor: LspServerDescriptor = serverDescriptor
      override val state: LspServerState = state
      override val initializeResult: InitializeResult = InitializeResult(capabilities)

      override fun sendNotification(lsp4jSender: (Lsp4jServer) -> Unit) {
        lsp4jSender(lsp4jServer)
      }

      override suspend fun <Lsp4jResponse> sendRequest(
        lsp4jSender: (Lsp4jServer) -> CompletableFuture<Lsp4jResponse>,
      ): Lsp4jResponse? = lsp4jSender(lsp4jServer).get()

      override fun <Lsp4jResponse> sendRequestSync(
        timeoutMs: Int,
        lsp4jSender: (Lsp4jServer) -> CompletableFuture<Lsp4jResponse>,
      ): Lsp4jResponse? {
        currentTimeout = timeoutMs
        return lsp4jSender(lsp4jServer).get()
      }

      override fun getDocumentIdentifier(file: VirtualFile): TextDocumentIdentifier =
        TextDocumentIdentifier(descriptor.getFileUri(file))

      override fun getDocumentVersion(document: Document): Int = documentVersion
    }
  }
}
