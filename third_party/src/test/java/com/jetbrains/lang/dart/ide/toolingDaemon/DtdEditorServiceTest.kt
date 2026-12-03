/*
 * Copyright 2026 The Chromium Authors. All rights reserved.
 * Use of this source code is governed by a BSD-style license that can be
 * found in the LICENSE file.
 */

package com.jetbrains.lang.dart.ide.toolingDaemon

import com.intellij.openapi.editor.LogicalPosition
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.testFramework.fixtures.BasePlatformTestCase

/**
 * Verifies 1-based DTD `Editor.navigateToCode` coordinate conversion and clamping in
 * [createNavigationDescriptor], which uses core [OpenFileDescriptor] instead of
 * `com.intellij.xdebugger.impl.XSourcePositionImpl`.
 */
class DtdEditorServiceTest : BasePlatformTestCase() {

  fun testConvertsOneBasedCoordinatesToZeroBasedDescriptor() {
    val file = myFixture.addFileToProject("sample.dart", "void main() {\n  print('hi');\n}\n").virtualFile
    val descriptor = createNavigationDescriptor(project, file, line = 2, column = 3)
    assertEquals(file, descriptor.file)
    assertEquals(1, descriptor.line)
    assertEquals(2, descriptor.column)
  }

  fun testClampsZeroLineAndColumnToZero() {
    val file = myFixture.addFileToProject("sample.dart", "void main() {}\n").virtualFile

    val bothZero = createNavigationDescriptor(project, file, line = 0, column = 0)
    assertEquals(0, bothZero.line)
    assertEquals(0, bothZero.column)

    val columnZero = createNavigationDescriptor(project, file, line = 2, column = 0)
    assertEquals(1, columnZero.line)
    assertEquals(0, columnZero.column)

    val lineZero = createNavigationDescriptor(project, file, line = 0, column = 4)
    assertEquals(0, lineZero.line)
    assertEquals(3, lineZero.column)
  }

  fun testNavigatesEditorCaretWithoutDebuggerImpl() {
    val file = myFixture.addFileToProject("sample.dart", "void main() {\n  print('hi');\n}\n").virtualFile
    val editorManager = FileEditorManager.getInstance(project)
    try {
      createNavigationDescriptor(project, file, line = 2, column = 3).navigate(false)
      val editor = requireNotNull(editorManager.selectedTextEditor) { "Expected editor to open for $file" }
      assertEquals(LogicalPosition(1, 2), editor.caretModel.logicalPosition)

      createNavigationDescriptor(project, file, line = 0, column = 0).navigate(false)
      assertEquals(LogicalPosition(0, 0), editor.caretModel.logicalPosition)
    } finally {
      editorManager.closeFile(file)
    }
  }
}
