/*
 * Copyright 2026 The Chromium Authors. All rights reserved.
 * Use of this source code is governed by a BSD-style license that can be
 * found in the LICENSE file.
 */
package com.jetbrains.lang.dart.lsp

import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.NlsContexts
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.dartlsp.api.LspServer
import com.intellij.platform.dartlsp.api.customization.LspCommandsSupport
import com.jetbrains.lang.dart.DartBundle
import com.jetbrains.lang.dart.logging.PluginLogger
import org.eclipse.lsp4j.Command
import org.eclipse.lsp4j.ExecuteCommandParams
import org.jetbrains.annotations.VisibleForTesting

/**
 * Custom [LspCommandsSupport] that resolves interactive commands via `command/resolve`
 * before executing `workspace/executeCommand`.
 *
 * When `command/resolve` returns non-empty [InteractiveExecuteCommandParams.formFields],
 * a modal [DartInteractiveFormDialog] is presented to collect and validate user answers
 * (both client-side via [RegexValidator] / type rules and server-side via follow-up
 * `command/resolve` rounds) before dispatching `workspace/executeCommand`.
 */
class DartLspCommandsSupport(private val project: Project) : LspCommandsSupport() {

    override fun executeCommand(server: LspServer, contextFile: VirtualFile, command: Command) {
        val app = ApplicationManager.getApplication()
        if (app.isWriteAccessAllowed) {
            // Completion insertion (LspCompletionItemInsertHandler) invokes executeCommand inside a
            // WriteAction on the EDT; defer so modal progress / dialog never runs under the write lock.
            app.invokeLater(
                { executeCommand(server, contextFile, command) },
                ModalityState.current(),
                project.disposed,
            )
            return
        }
        resolveAndExecuteCommand(server, command)
    }

    private fun resolveAndExecuteCommand(server: LspServer, command: Command) {
        val initialParams = InteractiveExecuteCommandParams(
            command = command.command,
            arguments = command.arguments,
        )
        val dialogTitle = command.title?.takeIf { it.isNotBlank() } ?: DartBundle.message("dart.title")
        val resolveResult = resolveCommandWithProgress(project, server, dialogTitle, initialParams)
        if (resolveResult.cancelled || project.isDisposed) return
        val resolved = resolveResult.params
        if (resolved == null) {
            notifyNoResponse(dialogTitle, command.command)
            return
        }
        if (resolved.formFields.isNullOrEmpty()) {
            sendExecuteCommand(server, resolved)
            return
        }
        val dialog = DartInteractiveFormDialog(project, server, dialogTitle, resolved)
        if (dialog.showAndGet() && !project.isDisposed) {
            val finalResolved = dialog.finalResolvedParams ?: return
            sendExecuteCommand(server, finalResolved)
        }
    }

    private fun notifyNoResponse(@NlsContexts.DialogTitle dialogTitle: String, commandName: String) {
        logger.warn("command/resolve returned no response for command '$commandName'")
        NotificationGroupManager.getInstance()
            .getNotificationGroup(NOTIFICATION_GROUP_ID)
            .createNotification(dialogTitle, DartBundle.message("dart.refactoring.lsp.no.response"), NotificationType.ERROR)
            .notify(project)
    }

    companion object {
        private const val NOTIFICATION_GROUP_ID = "Dart Analysis Server"
        private val logger = PluginLogger.createLogger(DartLspCommandsSupport::class.java)

        @VisibleForTesting
        internal fun sendExecuteCommand(server: LspServer, resolved: InteractiveExecuteCommandParams) {
            server.sendNotification {
                it.workspaceService.executeCommand(ExecuteCommandParams(resolved.command, resolved.arguments))
            }
        }
    }
}
