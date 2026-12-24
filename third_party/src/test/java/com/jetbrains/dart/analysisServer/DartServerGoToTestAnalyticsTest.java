// Copyright 2026 The Chromium Authors. All rights reserved.
// Use of this source code is governed by a BSD-style license that can be found in the LICENSE file.
package com.jetbrains.dart.analysisServer;

import com.intellij.openapi.actionSystem.CommonDataKeys;
import com.intellij.openapi.editor.ex.EditorEx;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.testFramework.fixtures.CodeInsightFixtureTestCase;
import com.intellij.testFramework.fixtures.impl.CodeInsightTestFixtureImpl;
import com.jetbrains.lang.dart.analytics.Analytics;
import com.jetbrains.lang.dart.analytics.AnalyticsData;
import com.jetbrains.lang.dart.util.DartTestUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Go to Test with the caret on a reference that the analysis server resolves to a declaration in another file.
 */
public class DartServerGoToTestAnalyticsTest extends CodeInsightFixtureTestCase {
  @Override
  public void setUp() throws Exception {
    super.setUp();
    DartTestUtils.configureDartSdk(myModule, myFixture.getTestRootDisposable(), true);
    ((CodeInsightTestFixtureImpl)myFixture).canChangeDocumentDuringHighlighting(true);
  }

  public void testReportsWithCaretOnReferenceToAnotherFile() {
    myFixture.addFileToProject("pubspec.yaml", "name: go_to_test\n");
    final PsiFile subject = myFixture.addFileToProject("lib/foo.dart", "class Foo {}\n");
    final PsiFile test = myFixture.addFileToProject("test/foo_test.dart", "import '../lib/foo.dart';\n\nvoid main() {\n  Foo();\n}\n");
    myFixture.openFileInEditor(test.getVirtualFile());
    myFixture.doHighlighting();
    myFixture.getEditor().getCaretModel().moveToOffset(test.getText().indexOf("Foo()") + 1);

    // The case under test: the editor's context names the declaration in the other file.
    final PsiElement target = CommonDataKeys.PSI_ELEMENT.getData(((EditorEx)myFixture.getEditor()).getDataContext());
    assertNotNull("The reference under the caret should resolve", target);
    assertEquals(subject, target.getContainingFile());

    final List<AnalyticsData> events = new ArrayList<>();
    Analytics.withReportObserver(events::add, () -> myFixture.performEditorAction("GotoTest"));

    assertEquals(1, events.size());
    assertEquals(Set.of("id", "type", "place"), events.get(0).getData().keySet());
    assertEquals("GotoTest", events.get(0).getData().get("id"));
    assertEquals("action", events.get(0).getData().get("type"));
    assertEquals(subject.getVirtualFile(), FileEditorManager.getInstance(getProject()).getSelectedFiles()[0]);
  }
}
