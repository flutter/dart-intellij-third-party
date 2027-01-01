/*
 * Copyright 2026 The Chromium Authors. All rights reserved.
 * Use of this source code is governed by a BSD-style license that can be
 * found in the LICENSE file.
 */
package com.jetbrains.lang.dart.lsp

import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.dartlsp.api.LspServer
import com.intellij.platform.dartlsp.api.LspServerSupportProvider
import com.intellij.platform.dartlsp.api.LspServerSupportProvider.LspServerStarter
import com.intellij.platform.dartlsp.api.lsWidget.LspServerWidgetItem
import com.jetbrains.lang.dart.analyzer.DartAnalysisServerService
import com.jetbrains.lang.dart.sdk.DartConfigurable
import icons.DartIcons

/**
 * Entry point registered in plugin.xml to declare the JetBrains native LSP server provider for Dart.
 *
 * In Full LSP mode ([DartFullLspMode.isEnabled]), this provider starts the native
 * `dart language-server --protocol=lsp` server when a supported file is opened and exposes it in
 * the Language Services status bar widget.
 *
 * In Bridge mode (when Full LSP mode is disabled), automatic startup is ignored because the bridge
 * lifecycle is driven manually by [DartAnalysisServerService] and [DartBridgeLspServerManager],
 * and the status bar widget is hidden.
 */
class DartLspServerSupportProvider : LspServerSupportProvider {
    override fun fileOpened(project: Project, file: VirtualFile, serverStarter: LspServerStarter) {
        if (!DartFullLspMode.isEnabled()) return
        if (!DartAnalysisServerService.isFileNameRespectedByAnalysisServer(file.name)) return
        if (!DartLspService.canStartServer(project)) return
        serverStarter.ensureServerStarted(DartLspServerDescriptor(project))
    }

    override fun createLspServerWidgetItem(lspServer: LspServer, currentFile: VirtualFile?): LspServerWidgetItem? {
        val descriptor = lspServer.descriptor as? DartLspServerDescriptor ?: return null
        if (!descriptor.isFullLsp) return null
        return LspServerWidgetItem(lspServer, currentFile, DartIcons.Dart_16, DartConfigurable::class.java)
    }
}
