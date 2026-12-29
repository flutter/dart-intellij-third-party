/*
 * Copyright 2026 The Chromium Authors. All rights reserved.
 * Use of this source code is governed by the Apache 2.0 license that can be
 * found in the LICENSE file.
 */
package com.jetbrains.lang.dart

import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.FileEditorManagerEvent
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.newvfs.impl.VfsRootAccess
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.toolWindow.ToolWindowHeadlessManagerImpl
import com.jetbrains.lang.dart.ide.errorTreeView.DartProblemsView
import java.lang.reflect.Proxy
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicBoolean

class DartEditorListenerTest : BasePlatformTestCase() {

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

  fun testNonDartProjectDoesNotInstantiateProblemsViewOrActivateToolWindow() {
    val toolWindow = AvailabilityTrackingToolWindow(project, available = false)
    val problemsViewInstantiated = AtomicBoolean(false)
    val projectProxy = createProjectProxy(
      problemsViewIfCreated = null,
      toolWindow = toolWindow,
      onProblemsViewGetService = { problemsViewInstantiated.set(true) },
    )
    val file = createLocalFile("Main.java", "class Main {}")
    val fileEditorManager = FileEditorManager.getInstance(project)

    val listener = DartEditorListener(projectProxy).apply { checkForSdkUpdate = {} }
    listener.fileOpened(fileEditorManager, file)
    listener.selectionChanged(FileEditorManagerEvent(fileEditorManager, null, null))
    listener.fileClosed(fileEditorManager, file)
    PlatformTestUtil.dispatchAllEventsInIdeEventQueue()

    assertFalse("Listener must not instantiate DartProblemsView in non-Dart projects", problemsViewInstantiated.get())
    assertFalse("Listener must not make Dart Analysis tool window available in non-Dart projects", toolWindow.isAvailable)
  }

  fun testUnavailableToolWindowIsNotActivatedEvenWhenProblemsViewExists() {
    val toolWindow = AvailabilityTrackingToolWindow(project, available = false)
    val problemsView = DartProblemsView.getInstance(project)
    problemsView.setInitialCurrentFileBeforeServerStart(null)
    val projectProxy = createProjectProxy(
      problemsViewIfCreated = problemsView,
      toolWindow = toolWindow,
    )

    val file = createLocalFile("a.dart", "void main() {}")
    val fileEditorManager = FileEditorManager.getInstance(project)
    fileEditorManager.openFile(file, true)

    val listener = DartEditorListener(projectProxy).apply { checkForSdkUpdate = {} }
    listener.fileOpened(fileEditorManager, file)
    listener.selectionChanged(FileEditorManagerEvent(fileEditorManager, null, null))
    PlatformTestUtil.dispatchAllEventsInIdeEventQueue()

    assertFalse("Dart Analysis tool window must remain unavailable when not yet activated", toolWindow.isAvailable)
    assertNull("currentFile must not be updated while Dart Analysis tool window is unavailable", problemsView.currentFile)
  }

  fun testListenerSyncsCurrentFileWhenToolWindowIsAvailable() {
    val toolWindow = AvailabilityTrackingToolWindow(project, available = true)
    val problemsView = DartProblemsView.getInstance(project)
    problemsView.setInitialCurrentFileBeforeServerStart(null)
    val projectProxy = createProjectProxy(
      problemsViewIfCreated = problemsView,
      toolWindow = toolWindow,
    )
    val listener = DartEditorListener(projectProxy).apply { checkForSdkUpdate = {} }

    val fileA = createLocalFile("a.dart", "void a() {}")
    val fileB = createLocalFile("b.dart", "void b() {}")
    val fileEditorManager = FileEditorManager.getInstance(project)

    fileEditorManager.openFile(fileA, true)
    listener.fileOpened(fileEditorManager, fileA)
    PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
    assertEquals(fileA, problemsView.currentFile)

    fileEditorManager.openFile(fileB, true)
    listener.selectionChanged(FileEditorManagerEvent(fileEditorManager, null, null))
    PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
    assertEquals(fileB, problemsView.currentFile)

    fileEditorManager.openFile(fileA, true)
    listener.selectionChanged(FileEditorManagerEvent(fileEditorManager, null, null))
    PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
    assertEquals(fileA, problemsView.currentFile)

    fileEditorManager.closeFile(fileA)
    fileEditorManager.closeFile(fileB)
    listener.fileClosed(fileEditorManager, fileA)
    PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
    assertNull(problemsView.currentFile)
  }

  fun testFileOpenedTriggersSdkUpdateCheckOnlyForDartAndPubspec() {
    val checkedProjects = mutableListOf<Project>()
    val listener = DartEditorListener(project).apply {
      checkForSdkUpdate = { checkedProjects.add(it) }
    }
    val fileEditorManager = FileEditorManager.getInstance(project)

    val dartFile = createLocalFile("main.dart", "void main() {}")
    val pubspecFile = createLocalFile("pubspec.yaml", "name: sample\n")
    val txtFile = createLocalFile("README.txt", "hello")

    listener.fileOpened(fileEditorManager, dartFile)
    assertEquals(1, checkedProjects.size)

    listener.fileOpened(fileEditorManager, pubspecFile)
    assertEquals(2, checkedProjects.size)

    listener.fileOpened(fileEditorManager, txtFile)
    assertEquals(2, checkedProjects.size)
  }

  fun testRegisteredAsProjectListenerInPluginXml() {
    val pluginXml = requireNotNull(
      DartEditorListener::class.java.classLoader.getResource("META-INF/plugin.xml")
    ).readText()
    assertTrue(
      "DartEditorListener must be registered in plugin.xml",
      pluginXml.contains("com.jetbrains.lang.dart.DartEditorListener"),
    )
    assertTrue(
      "DartEditorListener must subscribe to FileEditorManagerListener",
      pluginXml.contains("com.intellij.openapi.fileEditor.FileEditorManagerListener"),
    )
  }

  private fun createLocalFile(name: String, content: String): VirtualFile {
    val dir = tempDir ?: Files.createTempDirectory("dart-editor-listener-test").also {
      tempDir = it
      VfsRootAccess.allowRootAccess(testRootDisposable, it.toRealPath().toString())
    }
    val path = dir.resolve(name)
    Files.writeString(path, content)
    return requireNotNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path)) {
      "Failed to locate temp local VirtualFile for $path"
    }
  }

  private fun createProjectProxy(
    problemsViewIfCreated: DartProblemsView?,
    toolWindow: ToolWindow,
    onProblemsViewGetService: () -> Unit = {},
  ): Project {
    val toolWindowManager = object : ToolWindowHeadlessManagerImpl(project) {
      override fun getToolWindow(id: String?): ToolWindow? =
        if (id == DartProblemsView.TOOLWINDOW_ID) toolWindow else super.getToolWindow(id)
    }
    return Proxy.newProxyInstance(
      Project::class.java.classLoader,
      arrayOf(Project::class.java),
    ) { _, method, args ->
      when (method.name) {
        "getService" -> {
          when (args?.getOrNull(0)) {
            DartProblemsView::class.java -> {
              onProblemsViewGetService()
              method.invoke(project, *args)
            }
            ToolWindowManager::class.java -> toolWindowManager
            else -> method.invoke(project, *(args ?: emptyArray()))
          }
        }
        "getServiceIfCreated" -> {
          when (args?.getOrNull(0)) {
            DartProblemsView::class.java -> problemsViewIfCreated
            ToolWindowManager::class.java -> toolWindowManager
            else -> method.invoke(project, *(args ?: emptyArray()))
          }
        }
        else -> method.invoke(project, *(args ?: emptyArray()))
      }
    } as Project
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
