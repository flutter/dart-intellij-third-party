/*
 * Copyright 2026 The Chromium Authors. All rights reserved.
 * Use of this source code is governed by a BSD-style license that can be
 * found in the LICENSE file.
 */
package com.jetbrains.lang.dart.ide.refactoring

import com.intellij.psi.search.searches.ReferencesSearch
import com.intellij.refactoring.RefactoringSettings
import com.intellij.testFramework.LightVirtualFile
import com.jetbrains.lang.dart.DartCodeInsightFixtureTestCase
import com.jetbrains.lang.dart.psi.impl.DartFileReference
import com.jetbrains.lang.dart.sdk.DartConfigurable

class DartLspRenamePsiElementProcessorTest : DartCodeInsightFixtureTestCase() {

    fun testCanProcessElementReturnsFalseWhenNoLspServerRunning() {
        val processor = DartLspRenamePsiElementProcessor()
        val file = myFixture.addFileToProject("lib/a.dart", "class A {}")
        assertFalse(processor.canProcessElement(file))
    }

    fun testCanProcessElementDartFileWhenServerRunningDoesNotDependOnExperimentalFlag() {
        val processor = DartLspRenamePsiElementProcessor { _, _ -> true }
        val file = myFixture.addFileToProject("lib/a.dart", "class A {}")
        val dir = checkNotNull(file.containingDirectory)

        assertFalse(DartConfigurable.isExperimentalLspFeaturesEnabled(project))
        assertTrue(processor.canProcessElement(file))
        // Directories must not be claimed because DartFileReference never resolves to a directory;
        // claiming directories would suppress non-Dart references (e.g., pubspec.yaml, HTML, Markdown).
        assertFalse(processor.canProcessElement(dir))
    }

    fun testCanProcessElementNonDartFileReturnsFalse() {
        val processor = DartLspRenamePsiElementProcessor { _, _ -> true }
        val textFile = myFixture.addFileToProject("lib/readme.txt", "hello")
        assertFalse(processor.canProcessElement(textFile))
    }

    fun testCanProcessElementOutsideContentReturnsFalse() {
        val processor = DartLspRenamePsiElementProcessor { _, _ -> true }
        val lightFile = LightVirtualFile("outside.dart", "class Outside {}")
        val psiLightFile = checkNotNull(psiManager.findFile(lightFile))
        assertFalse(processor.canProcessElement(psiLightFile))
    }

    fun testFindReferencesFiltersOutDartFileReferenceButPreservesNonDartReferences() {
        val targetFile = myFixture.addFileToProject("lib/b.dart", "class B {}")
        val importerFile = myFixture.addFileToProject("lib/importer.dart", "import 'b.dart';\n")
        val pubspecFile = myFixture.addFileToProject(
            "pubspec.yaml",
            "name: ThisProject\ndependencies:\n  other:\n    path: lib/b.dart\n"
        )

        val allReferences = ReferencesSearch.search(targetFile, targetFile.useScope).findAll()
        assertTrue(
            "Expected DartFileReference in importer.dart",
            allReferences.any { it is DartFileReference && it.element.containingFile == importerFile }
        )
        assertTrue(
            "Expected non-Dart reference in pubspec.yaml",
            allReferences.any { it !is DartFileReference && it.element.containingFile == pubspecFile }
        )

        val settings = RefactoringSettings.getInstance()
        val prevSearchForRefs = settings.RENAME_SEARCH_FOR_REFERENCES_FOR_FILE
        try {
            settings.RENAME_SEARCH_FOR_REFERENCES_FOR_FILE = true
            val processor = DartLspRenamePsiElementProcessor { _, _ -> true }
            val filteredReferences = processor.findReferences(targetFile, targetFile.useScope, false)
            assertTrue(
                "DartFileReference must be filtered out to prevent duplicate/corrupted LSP edits",
                filteredReferences.none { it is DartFileReference }
            )
            assertTrue(
                "Non-Dart references (e.g., pubspec.yaml path references) must be preserved",
                filteredReferences.any { it.element.containingFile == pubspecFile }
            )
        } finally {
            settings.RENAME_SEARCH_FOR_REFERENCES_FOR_FILE = prevSearchForRefs
        }
    }

    fun testLocalRenameFallbackUpdatesDartImportWhenNoLspServerRunning() {
        val targetFile = myFixture.addFileToProject("lib/foo.dart", "class Foo {}")
        val importerFile = myFixture.addFileToProject("lib/importer.dart", "import 'foo.dart';\n")

        val settings = RefactoringSettings.getInstance()
        val prevSearchForRefs = settings.RENAME_SEARCH_FOR_REFERENCES_FOR_FILE
        try {
            settings.RENAME_SEARCH_FOR_REFERENCES_FOR_FILE = true
            myFixture.renameElement(targetFile, "bar.dart", false, false)
            assertEquals("import 'bar.dart';\n", importerFile.text)
        } finally {
            settings.RENAME_SEARCH_FOR_REFERENCES_FOR_FILE = prevSearchForRefs
        }
    }
}
