/*
 * Copyright 2026 The Chromium Authors. All rights reserved.
 * Use of this source code is governed by the Apache 2.0 license that can be
 * found in the LICENSE file.
 */
package com.jetbrains.lang.dart.projectView

import com.intellij.ide.projectView.PresentationData
import com.intellij.ide.projectView.ViewSettings
import com.intellij.ide.projectView.impl.nodes.PsiDirectoryNode
import com.intellij.ide.projectView.impl.nodes.PsiFileNode
import com.intellij.openapi.editor.colors.CodeInsightColors
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.jetbrains.lang.dart.analyzer.DartAnalysisServerService
import com.jetbrains.lang.dart.ide.errorTreeView.DartProblemsView
import org.dartlang.analysis.server.protocol.AnalysisError
import org.dartlang.analysis.server.protocol.Location
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy
import java.util.concurrent.atomic.AtomicBoolean

class DartNodeDecoratorTest : BasePlatformTestCase() {

  override fun tearDown() {
    try {
      project.getServiceIfCreated(DartProblemsView::class.java)?.clearAll()
    } finally {
      super.tearDown()
    }
  }

  fun testDoesNotInstantiateProblemsViewOrDasWhenProblemsViewNotCreated() {
    val psiFile = myFixture.addFileToProject("sub/main.dart", "void main() {}")
    val dasRequested = AtomicBoolean(false)
    val problemsViewGetServiceCalled = AtomicBoolean(false)
    val projectProxy = createProjectProxy(
      problemsViewIfCreated = null,
      onDasRequested = { dasRequested.set(true) },
      onProblemsViewGetService = { problemsViewGetServiceCalled.set(true) },
    )

    val presentation = PresentationData()
    DartNodeDecorator().decorate(PsiFileNode(projectProxy, psiFile, ViewSettings.DEFAULT), presentation)

    assertNull(presentation.textAttributesKey)
    assertFalse("DartNodeDecorator must not request DartAnalysisServerService", dasRequested.get())
    assertFalse("DartNodeDecorator must use getServiceIfCreated(DartProblemsView)", problemsViewGetServiceCalled.get())
  }

  fun testDecoratesFileAndParentDirectoryWithErrorsWithoutInstantiatingDas() {
    val psiFile = myFixture.addFileToProject("sub/main.dart", "void main() {}")
    val virtualFile = psiFile.virtualFile
    val problemsView = DartProblemsView.getInstance(project)
    problemsView.updateErrorsForFile(virtualFile.path, listOf(createAnalysisError(virtualFile, "ERROR")))

    val dasRequested = AtomicBoolean(false)
    val problemsViewGetServiceCalled = AtomicBoolean(false)
    val projectProxy = createProjectProxy(
      problemsViewIfCreated = problemsView,
      onDasRequested = { dasRequested.set(true) },
      onProblemsViewGetService = { problemsViewGetServiceCalled.set(true) },
    )

    val filePresentation = PresentationData()
    DartNodeDecorator().decorate(PsiFileNode(projectProxy, psiFile, ViewSettings.DEFAULT), filePresentation)
    assertEquals(CodeInsightColors.ERRORS_ATTRIBUTES, filePresentation.textAttributesKey)

    val dirPresentation = PresentationData()
    DartNodeDecorator().decorate(PsiDirectoryNode(projectProxy, psiFile.containingDirectory, ViewSettings.DEFAULT), dirPresentation)
    assertEquals(CodeInsightColors.ERRORS_ATTRIBUTES, dirPresentation.textAttributesKey)

    assertFalse("DartNodeDecorator must not request DartAnalysisServerService", dasRequested.get())
    assertFalse("DartNodeDecorator must use getServiceIfCreated(DartProblemsView)", problemsViewGetServiceCalled.get())
  }

  fun testDoesNotDecorateWarningsOrClearedErrors() {
    val psiFile = myFixture.addFileToProject("sub/warn.dart", "void main() {}")
    val virtualFile = psiFile.virtualFile
    val problemsView = DartProblemsView.getInstance(project)
    val projectProxy = createProjectProxy(problemsViewIfCreated = problemsView)

    problemsView.updateErrorsForFile(virtualFile.path, listOf(createAnalysisError(virtualFile, "WARNING")))
    val warningPresentation = PresentationData()
    DartNodeDecorator().decorate(PsiFileNode(projectProxy, psiFile, ViewSettings.DEFAULT), warningPresentation)
    assertNull(warningPresentation.textAttributesKey)

    problemsView.updateErrorsForFile(virtualFile.path, listOf(createAnalysisError(virtualFile, "ERROR")))
    problemsView.updateErrorsForFile(virtualFile.path, emptyList())
    val clearedFilePresentation = PresentationData()
    DartNodeDecorator().decorate(PsiFileNode(projectProxy, psiFile, ViewSettings.DEFAULT), clearedFilePresentation)
    assertNull(clearedFilePresentation.textAttributesKey)

    val clearedDirPresentation = PresentationData()
    DartNodeDecorator().decorate(PsiDirectoryNode(projectProxy, psiFile.containingDirectory, ViewSettings.DEFAULT), clearedDirPresentation)
    assertNull(clearedDirPresentation.textAttributesKey)
  }

  private fun createProjectProxy(
    problemsViewIfCreated: DartProblemsView?,
    onDasRequested: () -> Unit = {},
    onProblemsViewGetService: () -> Unit = {},
  ): Project = Proxy.newProxyInstance(
    Project::class.java.classLoader,
    arrayOf(Project::class.java),
  ) { _, method, args ->
    try {
      when (method.name) {
        "getService" -> {
          val serviceClass = args?.getOrNull(0) as? Class<*>
          if (serviceClass == DartAnalysisServerService::class.java) {
            onDasRequested()
          } else if (serviceClass == DartProblemsView::class.java) {
            onProblemsViewGetService()
          }
          method.invoke(project, *(args ?: emptyArray()))
        }
        "getServiceIfCreated" -> {
          val serviceClass = args?.getOrNull(0) as? Class<*>
          when (serviceClass) {
            DartAnalysisServerService::class.java -> {
              onDasRequested()
              null
            }
            DartProblemsView::class.java -> problemsViewIfCreated
            else -> method.invoke(project, *(args ?: emptyArray()))
          }
        }
        else -> method.invoke(project, *(args ?: emptyArray()))
      }
    } catch (e: InvocationTargetException) {
      throw e.targetException
    }
  } as Project

  private fun createAnalysisError(file: VirtualFile, severity: String): AnalysisError =
    AnalysisError(severity, "COMPILE_TIME_ERROR", Location(file.path, 0, 1, 1, 1, 1, 2), "Error", null, "error_code", null, null, false)
}
