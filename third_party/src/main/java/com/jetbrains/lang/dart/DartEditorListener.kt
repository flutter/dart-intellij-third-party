/*
 * Copyright 2026 The Chromium Authors. All rights reserved.
 * Use of this source code is governed by the Apache 2.0 license that can be
 * found in the LICENSE file.
 */
package com.jetbrains.lang.dart

import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.components.serviceIfCreated
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.FileEditorManagerEvent
import com.intellij.openapi.fileEditor.FileEditorManagerListener
import com.intellij.openapi.fileTypes.FileTypeRegistry
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.util.ModalityUiUtil
import com.jetbrains.lang.dart.ide.errorTreeView.DartProblemsView
import com.jetbrains.lang.dart.sdk.DartSdkUpdateChecker
import com.jetbrains.lang.dart.util.PubspecYamlUtil
import org.jetbrains.annotations.VisibleForTesting

/**
 * Project-level [FileEditorManagerListener] that handles editor-driven Dart UI/tooling tasks
 * independently of the legacy [com.jetbrains.lang.dart.analyzer.DartAnalysisServerService]:
 * - Triggers [DartSdkUpdateChecker.mayBeCheckForSdkUpdate] when opening `.dart` or `pubspec.yaml` files.
 * - Keeps [DartProblemsView]'s active file in sync for its "Current file" / "Current package" filters
 *   without activating the "Dart Analysis" tool window in non-Dart projects.
 */
class DartEditorListener(private val project: Project) : FileEditorManagerListener {

  @VisibleForTesting
  internal var checkForSdkUpdate: (Project) -> Unit = DartSdkUpdateChecker::mayBeCheckForSdkUpdate

  override fun fileOpened(source: FileEditorManager, file: VirtualFile) {
    if (PubspecYamlUtil.PUBSPEC_YAML == file.name ||
        FileTypeRegistry.getInstance().isFileOfType(file, DartFileType.INSTANCE)) {
      checkForSdkUpdate(source.project)
    }
    syncProblemsViewCurrentFile()
  }

  override fun selectionChanged(event: FileEditorManagerEvent) {
    syncProblemsViewCurrentFile()
  }

  override fun fileClosed(source: FileEditorManager, file: VirtualFile) {
    syncProblemsViewCurrentFile()
  }

  private fun syncProblemsViewCurrentFile() {
    ModalityUiUtil.invokeLaterIfNeeded(ModalityState.nonModal(), project.disposed) {
      val problemsView = project.serviceIfCreated<DartProblemsView>() ?: return@invokeLaterIfNeeded
      val toolWindow = ToolWindowManager.getInstance(project).getToolWindow(DartProblemsView.TOOLWINDOW_ID)
      if (toolWindow == null || !toolWindow.isAvailable) return@invokeLaterIfNeeded
      problemsView.setCurrentFile(getCurrentOpenFile(project))
    }
  }

  companion object {
    @JvmStatic
    fun getCurrentOpenFile(project: Project): VirtualFile? {
      val files = FileEditorManager.getInstance(project).selectedFiles
      return files.firstOrNull()?.takeIf { it.isInLocalFileSystem }
    }
  }
}
