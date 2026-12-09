/*
 * Copyright 2026 The Chromium Authors. All rights reserved.
 * Use of this source code is governed by a BSD-style license that can be
 * found in the LICENSE file.
 */
package com.jetbrains.lang.dart.ide.refactoring

import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ProjectFileIndex
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.dartlsp.api.LspServerManager
import com.intellij.platform.dartlsp.api.LspServerState
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiReference
import com.intellij.psi.search.SearchScope
import com.intellij.refactoring.rename.RenamePsiFileProcessor
import com.jetbrains.lang.dart.lsp.DartLspServerSupportProvider
import com.jetbrains.lang.dart.psi.DartFile
import com.jetbrains.lang.dart.psi.impl.DartFileReference
import com.jetbrains.lang.dart.sdk.DartSdk

/**
 * Filters out [DartFileReference] PSI usages when renaming Dart files while a `willRename`-capable
 * Dart LSP server is running.
 *
 * The `workspace/willRenameFiles` request and workspace edit application for Dart files and
 * directories are handled by the platform LSP `LspWillRenameFilesHandler` (IJPL-249183) on
 * `refactoringStarted`. Without this processor (`order="first"`), `RenameProcessor.findUsages`
 * would collect [DartFileReference] usages beforehand (which remain for local file-level Find
 * Usages) and `handleElementRename` would later re-slice already-updated import URIs using stale
 * cached ranges.
 *
 * Non-Dart references to renamed files (e.g., Markdown or HTML links) are preserved via
 * [RenamePsiFileProcessor.findReferences], and directories are left to the default platform
 * processor because [DartFileReference] never resolves to a directory. If no Dart LSP server is
 * running, [canProcessElement] returns `false` so local [DartFileReference] rename acts as a
 * fallback.
 */
class DartLspRenamePsiElementProcessor internal constructor(
    private val hasRunningWillRenameServer: (Project, VirtualFile) -> Boolean
) : RenamePsiFileProcessor() {

    @Suppress("unused") // Instantiated by IntelliJ platform via plugin.xml.
    constructor() : this(::defaultHasRunningWillRenameServer)

    override fun canProcessElement(element: PsiElement): Boolean {
        if (element !is DartFile) {
            return false
        }

        val project = element.project
        if (project.isDisposed || DartSdk.getDartSdk(project) == null) {
            return false
        }

        val vFile = element.virtualFile ?: return false
        if (!ProjectFileIndex.getInstance(project).isInContent(vFile)) {
            return false
        }

        return hasRunningWillRenameServer(project, vFile)
    }

    override fun findReferences(
        element: PsiElement,
        searchScope: SearchScope,
        searchInCommentsAndStrings: Boolean
    ): Collection<PsiReference> {
        // Filter out DartFileReference so it does not duplicate or corrupt LSP edits, while
        // preserving non-Dart references (e.g. Markdown, HTML) to the renamed file.
        return super.findReferences(element, searchScope, searchInCommentsAndStrings)
            .filterNot { it is DartFileReference }
    }

    companion object {
        private fun defaultHasRunningWillRenameServer(project: Project, file: VirtualFile): Boolean {
            if (project.isDisposed) return false
            return LspServerManager.getInstance(project)
                .getServersForProvider(DartLspServerSupportProvider::class.java)
                .any { server ->
                    server.state == LspServerState.Running &&
                        server.descriptor.roots.any { root -> VfsUtilCore.isAncestor(root, file, false) } &&
                        server.descriptor.clientCapabilities.workspace?.fileOperations?.willRename == true
                }
        }
    }
}
