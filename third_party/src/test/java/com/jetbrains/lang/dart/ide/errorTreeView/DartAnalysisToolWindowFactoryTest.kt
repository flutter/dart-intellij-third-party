/*
 * Copyright 2026 The Chromium Authors. All rights reserved.
 * Use of this source code is governed by the Apache 2.0 license that can be
 * found in the LICENSE file.
 */
package com.jetbrains.lang.dart.ide.errorTreeView

import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.newvfs.impl.VfsRootAccess
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.toolWindow.ToolWindowHeadlessManagerImpl
import com.jetbrains.lang.dart.analytics.Analytics
import com.jetbrains.lang.dart.analytics.AnalyticsData
import java.nio.file.Files
import java.nio.file.Path

class DartAnalysisToolWindowFactoryTest : BasePlatformTestCase() {

  private var tempDir: Path? = null

  override fun tearDown() {
    try {
      val fileEditorManager = FileEditorManager.getInstance(project)
      for (openFile in fileEditorManager.openFiles) {
        fileEditorManager.closeFile(openFile)
      }
      project.getServiceIfCreated(DartProblemsView::class.java)?.let {
        it.setInitialCurrentFileBeforeServerStart(null)
        it.clearAll()
      }
      tempDir?.toFile()?.deleteRecursively()
      tempDir = null
    } finally {
      super.tearDown()
    }
  }

  fun testCreateToolWindowContentInitializesCurrentFileFromOpenEditor() {
    val toolWindow = AvailabilityTrackingToolWindow(project, available = false)
    val problemsView = DartProblemsView.getInstance(project)
    problemsView.setInitialCurrentFileBeforeServerStart(null)

    val dir = Files.createTempDirectory("dart-tool-window-factory-test").also {
      tempDir = it
      VfsRootAccess.allowRootAccess(testRootDisposable, it.toRealPath().toString())
    }
    val path = dir.resolve("main.dart")
    Files.writeString(path, "void main() {}\n")
    val virtualFile = requireNotNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path))

    FileEditorManager.getInstance(project).openFile(virtualFile, true)
    PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
    assertNull("currentFile should still be null while tool window is unavailable", problemsView.currentFile)

    DartAnalysisToolWindowFactory().createToolWindowContent(project, toolWindow)

    assertEquals(virtualFile, problemsView.currentFile)
    assertTrue(toolWindow.isAvailable)
  }

  fun testShowingTheToolWindowReports() {
    val listener = DartAnalysisToolWindowFactory.DartToolWindowManagerListener(project)
    val events = mutableListOf<AnalyticsData>()

    Analytics.withReportObserver(events::add) {
      listener.toolWindowShown(NamedToolWindow(project, DartProblemsView.TOOLWINDOW_ID))
    }

    // Exact keys: nothing about why it was shown, or what it shows.
    val expected = mapOf("id" to "dart.problems.view.show", "type" to "action", "place" to "DartAnalysisToolWindow")
    assertEquals(listOf(expected), events.map { it.data })
    assertSame(project, events.single().project)
  }

  fun testShowingAnotherToolWindowReportsNothing() {
    val listener = DartAnalysisToolWindowFactory.DartToolWindowManagerListener(project)
    val events = mutableListOf<AnalyticsData>()

    Analytics.withReportObserver(events::add) { listener.toolWindowShown(NamedToolWindow(project, "Project")) }

    assertEmpty(events)
  }

  private class NamedToolWindow(project: Project, private val id: String) :
    ToolWindowHeadlessManagerImpl.MockToolWindow(project) {
    override fun getId(): String = id
  }

  private class AvailabilityTrackingToolWindow(project: Project, private var available: Boolean) :
    ToolWindowHeadlessManagerImpl.MockToolWindow(project) {
    override fun isAvailable(): Boolean = available

    override fun setAvailable(value: Boolean) {
      available = value
    }

    override fun setAvailable(value: Boolean, runnable: Runnable?) {
      available = value
      runnable?.run()
    }
  }
}
