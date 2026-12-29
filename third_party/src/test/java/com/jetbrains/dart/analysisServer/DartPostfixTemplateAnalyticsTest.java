// Copyright 2026 The Chromium Authors. All rights reserved.
// Use of this source code is governed by a BSD-style license that can be found in the LICENSE file.
package com.jetbrains.dart.analysisServer;

import com.intellij.codeInsight.template.postfix.templates.PostfixTemplate;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.psi.PsiElement;
import com.intellij.testFramework.fixtures.CodeInsightFixtureTestCase;
import com.intellij.testFramework.fixtures.impl.CodeInsightTestFixtureImpl;
import com.jetbrains.lang.dart.analytics.Analytics;
import com.jetbrains.lang.dart.analytics.AnalyticsData;
import com.jetbrains.lang.dart.analyzer.DartAnalysisServerService;
import com.jetbrains.lang.dart.ide.template.postfix.DartPostfixTemplateProvider;
import com.jetbrains.lang.dart.ide.template.postfix.DartRemotePostfixTemplate;
import com.jetbrains.lang.dart.util.DartTestUtils;
import org.dartlang.analysis.server.protocol.SourceChange;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Checks the analytics events sent when a postfix template is expanded. The analysis server defines and expands the templates.
 */
public class DartPostfixTemplateAnalyticsTest extends CodeInsightFixtureTestCase {
  // As the platform leaves the file when it expands "b.if" or "b!": the key is already deleted.
  private static final String BOOL_EXPRESSION = "main() {\n  bool b = true;\n  b<caret>\n}\n";

  @Override
  public void setUp() throws Exception {
    super.setUp();
    DartTestUtils.configureDartSdk(myModule, myFixture.getTestRootDisposable(), true);
    DartAnalysisServerService.getInstance(getProject()).serverReadyForRequest();
    ((CodeInsightTestFixtureImpl)myFixture).canChangeDocumentDuringHighlighting(true);
  }

  public void testAnExpansionReportsTheTemplate() {
    final List<AnalyticsData> events = expand(".if", BOOL_EXPRESSION);

    assertExpansionEvent("Dart.postfixTemplate.if", events);
    // The expansion still does its job.
    final String after = myFixture.getEditor().getDocument().getText();
    assertTrue(after, after.contains("if (b)"));
  }

  public void testTheNegationTemplateReportsAsBang() {
    final List<AnalyticsData> events = expand("!", BOOL_EXPRESSION);

    assertExpansionEvent("Dart.postfixTemplate.bang", events);
    final String after = myFixture.getEditor().getDocument().getText();
    assertTrue(after, after.contains("!b"));
  }

  public void testAnExpansionWithNoEditsReportsNothing() {
    // Nothing to make an "if" of. (The platform asks whether a template applies before it expands one, so this is rare.)
    final String before = "main() {\n  <caret>\n}\n";
    openInEditor(before);
    // The server does answer, with a change that has no edits: that is what makes this different from no answer at all.
    final SourceChange change = DartAnalysisServerService.getInstance(getProject())
      .edit_getPostfixCompletion(myFixture.getFile().getVirtualFile(), myFixture.getCaretOffset(), ".if");
    assertNotNull("The analysis server didn't answer", change);
    assertEmpty(change.getEdits());

    assertEmpty(expandAtCaret(".if"));

    assertEquals(before.replace("<caret>", ""), myFixture.getEditor().getDocument().getText());
  }

  public void testEveryServerTemplateIsReportedByName() {
    // A template that isn't in DartRemotePostfixTemplate's list is reported as "other". If the SDK adds one, add it to the list.
    final List<String> unlisted = serverTemplates().stream()
      .map(PostfixTemplate::getKey)
      .filter(key -> DartRemotePostfixTemplate.analyticsIdFor(key).equals("Dart.postfixTemplate.other"))
      .sorted()
      .toList();

    assertEmpty("The analysis server has postfix templates that aren't in DartRemotePostfixTemplate's list", unlisted);
  }

  private void assertExpansionEvent(@NotNull String id, @NotNull List<AnalyticsData> events) {
    final AnalyticsData event = assertOneElement(events);
    assertEquals(id, event.getId());
    assertEquals("action", event.getData().get("type"));
    assertEquals(DartRemotePostfixTemplate.PLACE, event.getData().get("place"));
    // Nothing else: not the code.
    assertEquals(Set.of("id", "type", "place"), event.getData().keySet());
    assertSame(getProject(), event.getProject());
  }

  /** Opens a Dart file with {@code text} and expands the server's template with the given key at the caret. */
  private @NotNull List<AnalyticsData> expand(@NotNull String key, @NotNull String text) {
    openInEditor(text);
    return expandAtCaret(key);
  }

  private void openInEditor(@NotNull String text) {
    myFixture.configureByText("postfix.dart", text);
    // Apparently, highlighting causes the editor and analysis server to be in sync with the file system.
    myFixture.doHighlighting();
  }

  /**
   * Expands the server's template with the given key at the caret as the platform does (in a write command, with the element before
   * the caret as the context), and returns the analytics events reported meanwhile.
   */
  private @NotNull List<AnalyticsData> expandAtCaret(@NotNull String key) {
    final PostfixTemplate template = serverTemplates().stream().filter(candidate -> key.equals(candidate.getKey())).findFirst()
      .orElseThrow(() -> new AssertionError("The analysis server has no postfix template '" + key + "'"));
    final PsiElement context = myFixture.getFile().findElementAt(Math.max(0, myFixture.getCaretOffset() - 1));
    assertNotNull(context);

    final List<AnalyticsData> events = new ArrayList<>();
    Analytics.withReportObserver(
      events::add, () -> WriteCommandAction.runWriteCommandAction(getProject(), () -> template.expand(context, myFixture.getEditor())));
    return events;
  }

  /** The templates that the running analysis server defines. */
  private @NotNull Set<PostfixTemplate> serverTemplates() {
    final DartAnalysisServerService service = DartAnalysisServerService.getInstance(getProject());
    DartPostfixTemplateProvider.initializeTemplates(service);
    final Set<PostfixTemplate> templates = DartPostfixTemplateProvider.getTemplates(service.getSdkVersion());
    assertNotNull("The analysis server listed no postfix templates", templates);
    return templates;
  }
}
