/*
 * Copyright 2026 The Chromium Authors. All rights reserved.
 * Use of this source code is governed by a BSD-style license that can be
 * found in the LICENSE file.
 */
package com.jetbrains.lang.dart.lsp

import com.intellij.openapi.application.ApplicationManager
import com.intellij.platform.dartlsp.util.getDocumentFilterPattern
import com.intellij.platform.dartlsp.util.messageIfStringOrEmpty
import com.jetbrains.lang.dart.DartCodeInsightFixtureTestCase
import com.jetbrains.lang.dart.analyzer.DartAnalysisServerService
import org.eclipse.lsp4j.Diagnostic
import org.eclipse.lsp4j.DiagnosticSeverity
import org.eclipse.lsp4j.DocumentFilter
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.Range
import java.util.concurrent.Callable
import java.util.concurrent.TimeUnit

class DartLspDiagnosticConverterTest : DartCodeInsightFixtureTestCase() {

    fun testConvertErrorDiagnostic() {
        val testFile = myFixture.addFileToProject(
            "lib/test_diag.dart",
            """
            void main() {
              int x = "string";
            }
            """.trimIndent()
        )
        val fileUri = "file://${testFile.virtualFile.path}"
        val das = DartAnalysisServerService.getInstance(project)

        val diagnostic = Diagnostic(
            Range(Position(1, 10), Position(1, 18)),
            "A value of type 'String' can't be assigned to a variable of type 'int'.",
            DiagnosticSeverity.Error,
            "dart",
            "invalid_assignment"
        )

        val error = DartLspDiagnosticConverter.convertDiagnosticToAnalysisError(
            project,
            fileUri,
            diagnostic
        )

        assertEquals("ERROR", error.severity)
        assertEquals("COMPILE_TIME_ERROR", error.type)
        assertEquals("invalid_assignment", error.code)
        assertEquals("A value of type 'String' can't be assigned to a variable of type 'int'.", error.message)
        assertEquals(2, error.location.startLine) // 1-indexed line number in table
        assertEquals(2, error.location.endLine)

        // Verify deprecated overload with das maintains backwards compatibility
        @Suppress("DEPRECATION")
        val errorWithDas = DartLspDiagnosticConverter.convertDiagnosticToAnalysisError(
            project,
            das,
            fileUri,
            diagnostic
        )
        assertEquals(error.code, errorWithDas.code)
        assertEquals(error.message, errorWithDas.message)
    }

    fun testConvertDiagnosticsListWithoutDas() {
        val testFile = myFixture.addFileToProject(
            "lib/test_list.dart",
            "void main() { int x = 'str'; }"
        )
        val fileUri = "file://${testFile.virtualFile.path}"
        val diagnostic = Diagnostic(
            Range(Position(0, 14), Position(0, 21)),
            "Type error",
            DiagnosticSeverity.Error,
            "dart",
            "type_error"
        )
        val errors = DartLspDiagnosticConverter.convertDiagnostics(project, fileUri, listOf(diagnostic))
        assertEquals(1, errors.size)
        assertEquals("type_error", errors[0].code)
    }

    fun testConvertTodoDiagnostic() {
        val testFile = myFixture.addFileToProject(
            "lib/test_todo.dart",
            "// TODO: fix this"
        )
        val fileUri = "file://${testFile.virtualFile.path}"
        val das = DartAnalysisServerService.getInstance(project)

        val diagnostic = Diagnostic(
            Range(Position(0, 3), Position(0, 17)),
            "TODO: fix this",
            DiagnosticSeverity.Information,
            "dart",
            "todo"
        )

        val error = DartLspDiagnosticConverter.convertDiagnosticToAnalysisError(
            project,
            das,
            fileUri,
            diagnostic
        )

        assertEquals("INFO", error.severity)
        assertEquals("TODO", error.type)
        assertEquals("todo", error.code)
        assertEquals(1, error.location.startLine)
    }

    fun testLsp4jCompatibilityHelpers() {
        val diagnostic = Diagnostic(
            Range(Position(0, 0), Position(0, 5)),
            "Diagnostic message",
            DiagnosticSeverity.Warning,
            "dart",
            "warning_code"
        )
        assertEquals(
            "Diagnostic message",
            diagnostic.messageIfStringOrEmpty
        )

        val filter = DocumentFilter().apply {
            language = "dart"
            pattern = "**/*.dart"
        }
        val filterPattern = getDocumentFilterPattern(filter)
        assertNotNull(filterPattern)
        assertEquals(true, filterPattern?.isLeft)
        assertEquals("**/*.dart", filterPattern?.left)
    }

    fun testConvertDiagnosticFromBackgroundThread() {
        val testFile = myFixture.addFileToProject(
            "lib/test_bg_diag.dart",
            """
            void main() {
              int x = "string";
            }
            """.trimIndent()
        )
        val fileUri = testFile.virtualFile.url
        val das = DartAnalysisServerService.getInstance(project)
        val diagnostic = Diagnostic(
            Range(Position(1, 10), Position(1, 18)),
            "Type mismatch",
            DiagnosticSeverity.Error,
            "dart",
            "invalid_assignment"
        )

        val error = ApplicationManager.getApplication().executeOnPooledThread(Callable {
            assertFalse(ApplicationManager.getApplication().isReadAccessAllowed)
            DartLspDiagnosticConverter.convertDiagnosticToAnalysisError(project, das, fileUri, diagnostic)
        }).get(10, TimeUnit.SECONDS)

        assertEquals("ERROR", error.severity)
        assertEquals(2, error.location.startLine)
        assertEquals(8, error.location.length)
    }
}

