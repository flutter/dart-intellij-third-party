/*
 * Copyright 2026 The Chromium Authors. All rights reserved.
 * Use of this source code is governed by the Apache 2.0 license that can be
 * found in the LICENSE file.
 */
package com.jetbrains.lang.dart.ide.errorTreeView

import com.intellij.icons.AllIcons
import com.intellij.openapi.actionSystem.ActionGroup
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.Separator
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.command.CommandProcessor
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Computable
import com.intellij.openapi.util.NlsSafe
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.dartlsp.api.LspServer
import com.intellij.platform.dartlsp.api.LspServerManager
import com.intellij.platform.dartlsp.api.LspServerState
import com.intellij.platform.dartlsp.api.customization.LspIntentionAction
import com.intellij.util.OpenSourceUtil
import com.jetbrains.lang.dart.analytics.Analytics
import com.jetbrains.lang.dart.analytics.AnalyticsData
import com.jetbrains.lang.dart.lsp.DartLspServerSupportProvider
import org.dartlang.analysis.server.protocol.Location
import org.eclipse.lsp4j.CodeAction
import org.eclipse.lsp4j.CodeActionContext
import org.eclipse.lsp4j.CodeActionKind
import org.eclipse.lsp4j.CodeActionParams
import org.eclipse.lsp4j.CodeActionTriggerKind
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.Range
import org.jetbrains.annotations.VisibleForTesting

/**
 * Fetches and applies LSP `textDocument/codeAction` quick fixes for the Dart Analysis tool window's
 * right-click context menu.
 *
 * The returned [ActionGroup] runs [ActionGroup.getChildren] on [ActionUpdateThread.BGT] with a
 * bounded timeout so opening the context menu never blocks the EDT, while still allowing the server
 * to resolve diagnostics for closed files.
 */
internal object DartProblemsViewLspQuickFixes {
  // Matches legacy DartAnalysisServerService.GET_FIXES_TIMEOUT for background requests; since
  // getChildren() runs on BGT and honors ProgressManager.checkCanceled(), this never stalls the EDT.
  @VisibleForTesting
  const val DEFAULT_TIMEOUT_MS: Int = 1000

  @JvmStatic
  fun createActionGroup(project: Project, problem: DartProblem, file: VirtualFile): ActionGroup =
    createActionGroup(project, file, problem.location, problem.code)

  @VisibleForTesting
  fun createActionGroup(
    project: Project,
    file: VirtualFile,
    location: Location,
    problemCode: String,
    timeoutMs: Int = DEFAULT_TIMEOUT_MS,
    serverProvider: (Project, VirtualFile) -> LspServer? = ::findRunningServer,
  ): ActionGroup = object : ActionGroup(), DumbAware {
    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun getChildren(e: AnActionEvent?): Array<AnAction> {
      val range = toLspRange(location)
      val server = serverProvider(project, file) ?: return EMPTY_ARRAY
      val actions = fetchQuickFixes(server, file, range, problemCode, timeoutMs)
      if (actions.isEmpty()) return EMPTY_ARRAY
      return Array(actions.size + 1) { index ->
        if (index == 0) {
          Separator.getInstance()
        } else {
          createQuickFixAction(project, server, file, range, actions[index - 1])
        }
      }
    }
  }

  @VisibleForTesting
  fun findRunningServer(project: Project, file: VirtualFile): LspServer? {
    if (project.isDefault || project.isDisposed || !file.isValid) return null
    return LspServerManager.getInstance(project)
      .getServersForProvider(DartLspServerSupportProvider::class.java)
      .firstOrNull { it.state == LspServerState.Running && it.descriptor.isSupportedFile(file) }
  }

  @VisibleForTesting
  fun toLspRange(location: Location): Range {
    val startLine = (location.startLine - 1).coerceAtLeast(0)
    val startCharacter = (location.startColumn - 1).coerceAtLeast(0)
    val rawEndLine = ((location.endLine ?: location.startLine) - 1).coerceAtLeast(0)
    val rawEndCharacter = ((location.endColumn ?: location.startColumn) - 1).coerceAtLeast(0)
    val start = Position(startLine, startCharacter)
    val end = if (rawEndLine < startLine || (rawEndLine == startLine && rawEndCharacter < startCharacter)) {
      Position(startLine, startCharacter)
    } else {
      Position(rawEndLine, rawEndCharacter)
    }
    return Range(start, end)
  }

  private fun fetchQuickFixes(
    server: LspServer,
    file: VirtualFile,
    range: Range,
    problemCode: String,
    timeoutMs: Int,
  ): List<CodeAction> {
    if (!file.isValid || server.state != LspServerState.Running) return emptyList()
    val context = CodeActionContext(emptyList(), listOf(CodeActionKind.QuickFix)).apply {
      triggerKind = CodeActionTriggerKind.Invoked
    }
    val params = CodeActionParams(server.getDocumentIdentifier(file), range, context)
    val results = server.sendRequestSync(timeoutMs) { it.textDocumentService.codeAction(params) }
      ?: return emptyList()
    return results.asSequence()
      .mapNotNull { it.right }
      .filter { isMatchingQuickFix(it, problemCode) }
      .toList()
  }

  private fun isMatchingQuickFix(codeAction: CodeAction, problemCode: String): Boolean {
    if (codeAction.disabled != null || codeAction.title.isNullOrEmpty()) return false
    val kind = codeAction.kind
    if (kind != null && kind != CodeActionKind.QuickFix && !kind.startsWith("${CodeActionKind.QuickFix}.")) {
      return false
    }
    val diagnostics = codeAction.diagnostics
    if (problemCode.isEmpty() || diagnostics.isNullOrEmpty()) return true
    return diagnostics.any { diagnostic ->
      val code = diagnostic.code?.let { if (it.isLeft) it.left else it.right?.toString() }
      code == problemCode
    }
  }

  private fun createQuickFixAction(
    project: Project,
    server: LspServer,
    file: VirtualFile,
    range: Range,
    codeAction: CodeAction,
  ): AnAction {
    val fixTitle: @NlsSafe String = codeAction.title
    return object : DumbAwareAction(fixTitle, null, AllIcons.Actions.QuickfixBulb) {
      override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

      override fun actionPerformed(event: AnActionEvent) {
        applyQuickFix(project, server, file, range, codeAction, fixTitle, event)
      }
    }
  }

  private fun applyQuickFix(
    project: Project,
    server: LspServer,
    file: VirtualFile,
    range: Range,
    codeAction: CodeAction,
    fixTitle: @NlsSafe String,
    event: AnActionEvent,
  ) {
    if (project.isDisposed || !file.isValid || server.state != LspServerState.Running) return
    val intention = LspIntentionAction(server, codeAction)
    var available = false
    val completed = ProgressManager.getInstance().runProcessWithProgressSynchronously(
      {
        available = ApplicationManager.getApplication().runReadAction(
          Computable { !project.isDisposed && file.isValid && intention.isAvailable() },
        )
      },
      fixTitle,
      true,
      project,
    )
    if (!completed || !available || project.isDisposed || !file.isValid) return

    OpenSourceUtil.navigate(OpenFileDescriptor(project, file, range.start.line, range.start.character))
    CommandProcessor.getInstance().executeCommand(project, { intention.invoke(file) }, fixTitle, null)
    // This anonymous action isn't registered, so report it with an explicit id.
    Analytics.report(AnalyticsData.forAction(DartProblemsViewPanel.APPLY_FIX_ACTION_ID, event))
  }
}
