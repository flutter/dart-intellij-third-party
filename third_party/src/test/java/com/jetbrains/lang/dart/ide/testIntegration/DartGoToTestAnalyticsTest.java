// Copyright 2026 The Chromium Authors. All rights reserved.
// Use of this source code is governed by a BSD-style license that can be found in the LICENSE file.
package com.jetbrains.lang.dart.ide.testIntegration;

import com.intellij.openapi.actionSystem.ActionManager;
import com.intellij.openapi.actionSystem.ActionUiKind;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.editor.ex.EditorEx;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiFile;
import com.jetbrains.lang.dart.DartCodeInsightFixtureTestCase;
import com.jetbrains.lang.dart.analytics.Analytics;
import com.jetbrains.lang.dart.analytics.AnalyticsData;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Performs the platform's Go to Test action, which finds its targets with {@link DartTestFinder}, and checks what it reports.
 */
public class DartGoToTestAnalyticsTest extends DartCodeInsightFixtureTestCase {
  private static final String GOTO_TEST = "GotoTest";

  public void testEachDirectionReportsOneEvent() {
    myFixture.addFileToProject("pubspec.yaml", "");
    final PsiFile subject = myFixture.addFileToProject("lib/foo.dart", "class Foo {}");
    final PsiFile test = myFixture.addFileToProject("test/foo_test.dart", "void main() {}");

    assertGoToTestEvent(perform(subject));
    assertEquals(test.getVirtualFile(), selectedFile());
    assertGoToTestEvent(perform(test));
    assertEquals(subject.getVirtualFile(), selectedFile());
  }

  public void testReportsWhenNothingIsFound() {
    myFixture.addFileToProject("pubspec.yaml", "");
    final PsiFile subject = myFixture.addFileToProject("lib/foo.dart", "class Foo {}");

    assertGoToTestEvent(perform(subject));
    assertEquals(subject.getVirtualFile(), selectedFile());
  }

  public void testNonDartFileReportsNothing() {
    myFixture.addFileToProject("pubspec.yaml", "");
    final PsiFile notes = myFixture.addFileToProject("lib/notes.txt", "notes");

    // DartTestFinder takes any file as a source element, so the action is enabled here too: it runs, and reports nothing.
    myFixture.openFileInEditor(notes.getVirtualFile());
    assertTrue(isGoToTestEnabled());

    assertEmpty(perform(notes));
  }

  private List<AnalyticsData> perform(final PsiFile file) {
    myFixture.openFileInEditor(file.getVirtualFile());
    final List<AnalyticsData> events = new ArrayList<>();
    Analytics.withReportObserver(events::add, () -> myFixture.performEditorAction(GOTO_TEST));
    return events;
  }

  private boolean isGoToTestEnabled() {
    final AnAction action = ActionManager.getInstance().getAction(GOTO_TEST);
    final AnActionEvent event =
      AnActionEvent.createEvent(action, ((EditorEx)myFixture.getEditor()).getDataContext(), null, "", ActionUiKind.NONE, null);
    action.update(event);
    return event.getPresentation().isEnabledAndVisible();
  }

  private VirtualFile selectedFile() {
    return FileEditorManager.getInstance(getProject()).getSelectedFiles()[0];
  }

  private static void assertGoToTestEvent(final List<AnalyticsData> events) {
    assertEquals(1, events.size());
    final AnalyticsData event = events.get(0);
    // Exact keys: nothing about the file, the test, or what was found.
    assertEquals(Set.of("id", "type", "place"), event.getData().keySet());
    assertEquals(GOTO_TEST, event.getData().get("id"));
    assertEquals("action", event.getData().get("type"));
  }
}
