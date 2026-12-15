// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.lang.dart.analyzer

import com.google.dart.server.AnalysisServerSocket
import com.google.dart.server.DartLspWorkspaceApplyEditRequestConsumer
import com.google.dart.server.ShowMessageRequestConsumer
import com.google.dart.server.internal.remote.RemoteAnalysisServerImpl
import com.intellij.ide.BrowserUtil
import com.intellij.notification.Notification
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.NlsSafe
import com.intellij.util.concurrency.annotations.RequiresWriteLock
import com.jetbrains.lang.dart.DartBundle
import com.jetbrains.lang.dart.DartSettingsAnalyticsService
import com.jetbrains.lang.dart.logging.PluginLogger
import com.jetbrains.lang.dart.sdk.DartConfigurable
import kotlinx.coroutines.launch
import org.dartlang.analysis.server.protocol.*
import org.jetbrains.annotations.VisibleForTesting

private val LOG = PluginLogger.createLogger(DartAnalysisServerImpl::class.java)

/**
 * The analytics place and id of a click on any action of a notification that shows a question from the analysis
 * server.
 */
internal const val SERVER_MESSAGE_PLACE = "DartAnalysisServerNotification"
internal const val SERVER_MESSAGE_ACTION_ID = "Dart.analysisServer.promptAction"

/**
 * The notification that shows a question from the analysis server. A click on any of its actions reports an action
 * event with this notification as its place and one fixed id: the message and the actions' labels come from the
 * server, so they are never reported.
 *
 * @param onAction is passed the label of the clicked action. It answers the server, so it runs before the click is
 *   reported.
 */
@VisibleForTesting
internal fun createServerMessageNotification(
  project: Project,
  message: @NlsSafe String,
  notificationType: NotificationType,
  actionLabels: List<@NlsSafe String>,
  onAction: (String) -> Unit,
): Notification =
  NotificationGroupManager.getInstance()
    .getNotificationGroup("Dart Analysis Server")
    .createNotification(message, notificationType)
    .also { notification ->
      for (actionLabel in actionLabels) {
        notification.addAction(object : AnAction(actionLabel) {
          override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

          override fun actionPerformed(e: AnActionEvent) {
            notification.expire()
            onAction(actionLabel)
            DartSettingsAnalyticsService.reportClickWhenUsable(project, SERVER_MESSAGE_ACTION_ID, SERVER_MESSAGE_PLACE)
          }
        })
      }
    }

internal class DartAnalysisServerImpl(private val project: Project, socket: AnalysisServerSocket) : RemoteAnalysisServerImpl(socket) {

  override fun server_openUrlRequest(url: String) = BrowserUtil.browse(url)

  override fun server_showMessageRequest(
    messageType: String,
    message: @NlsSafe String,
    messageActions: List<MessageAction>,
    consumer: ShowMessageRequestConsumer,
  ) {
    val notificationType: NotificationType = when (messageType) {
      MessageType.ERROR -> NotificationType.ERROR
      MessageType.WARNING -> NotificationType.WARNING
      else -> NotificationType.INFORMATION
    }

    createServerMessageNotification(project, message, notificationType, messageActions.map { it.label }) {
      consumer.computedMessageActions(it)
    }.notify(project)
  }

  override fun lsp_workspaceApplyEdit(params: DartLspApplyWorkspaceEditParams, consumer: DartLspWorkspaceApplyEditRequestConsumer) {
    if (DartConfigurable.isExperimentalLspFeaturesEnabled(project)) {
      // When experimental LSP features are enabled, workspace/applyEdit is handled by DartBridgeLspServer,
      // which forwards it to the LSP LanguageClient proxy and sends the legacy response to DAS when applied.
      return
    }

    DartAnalysisServerService.getInstance(project).serviceScope.launch {
      val label: @NlsSafe String? = params.label
      val commandName: String = label ?: DartBundle.message("code.changes.by.dart.analysis.server")

      val result = runCatching {
        WriteCommandAction.writeCommandAction(project)
          .withName(commandName)
          .compute<Boolean, Throwable> {
            applyWorkspaceEdit(params.workspaceEdit)
          }
      }
      consumer.workspaceEditApplied(DartLspApplyWorkspaceEditResult(result.getOrDefault(false)))
      result.getOrThrow()
    }
  }

  @RequiresWriteLock
  private fun applyWorkspaceEdit(workspaceEdit: DartLspWorkspaceEdit): Boolean {
    val documentChanges = workspaceEdit.documentChanges ?: return false

    for (change in documentChanges) {
      when (change) {
        is DartLspTextDocumentEdit -> {
          val uri = change.textDocument.uri
          val virtualFile = getDartFileInfo(project, uri).findFile() ?: return false
          val document = FileDocumentManager.getInstance().getDocument(virtualFile) ?: return false
          if (!applyTextEdits(document, change.edits)) return false
        }
        else -> {
          LOG.warn("Unsupported document change type: ${change::class.java.simpleName}")
          return false
        }
      }
    }
    return true
  }
}
