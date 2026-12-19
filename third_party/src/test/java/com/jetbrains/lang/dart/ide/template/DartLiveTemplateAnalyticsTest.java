// Copyright 2026 The Chromium Authors. All rights reserved.
// Use of this source code is governed by a BSD-style license that can be found in the LICENSE file.
package com.jetbrains.lang.dart.ide.template;

import com.intellij.codeInsight.template.TemplateManager;
import com.intellij.codeInsight.template.impl.TemplateImpl;
import com.intellij.codeInsight.template.impl.TemplateManagerImpl;
import com.intellij.codeInsight.template.impl.TemplateSettings;
import com.intellij.codeInsight.template.impl.TemplateState;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.jetbrains.lang.dart.analytics.Analytics;
import com.jetbrains.lang.dart.analytics.AnalyticsData;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Checks the analytics events sent when the plugin's live templates are used.
 */
public class DartLiveTemplateAnalyticsTest extends BasePlatformTestCase {

  @Override
  protected void setUp() throws Exception {
    super.setUp();
    // Keep a started template open until the test ends it, as in the IDE.
    TemplateManagerImpl.setTemplateTesting(getTestRootDisposable());
    myFixture.configureByText("main.dart", "");
  }

  public void testEachDartTemplateReportsItsOwnId() {
    // In a fixed order: each template is inserted after the one before it.
    for (String key : DartLiveTemplateListener.KEYS.stream().sorted().toList()) {
      // The template as the plugin ships it: this also checks its key and group against the listener's list.
      final TemplateImpl template = TemplateSettings.getInstance().getTemplate(key, DartLiveTemplateListener.GROUP);
      assertNotNull("The plugin has no live template '" + key + "'", template);

      final AnalyticsData event = assertOneElement(start(template));

      assertEquals("Dart.liveTemplate." + key, event.getId());
      assertEquals("action", event.getData().get("type"));
      assertEquals(DartLiveTemplateListener.PLACE, event.getData().get("place"));
      // Nothing else: not the template's text, or what was typed into it.
      assertEquals(Set.of("id", "type", "place"), event.getData().keySet());
      assertSame(getProject(), event.getProject());
    }
  }

  public void testEveryShippedDartTemplateIsInTheList() {
    final List<String> shipped =
      Arrays.stream(TemplateSettings.getInstance().getTemplates())
        .filter(template -> DartLiveTemplateListener.GROUP.equals(template.getGroupName()))
        .map(TemplateImpl::getKey)
        .sorted()
        .toList();

    assertEquals(DartLiveTemplateListener.KEYS.stream().sorted().toList(), shipped);
  }

  public void testOtherTemplatesAreNotReported() {
    // A user's own template, added to the plugin's group: its abbreviation could say anything.
    assertEmpty(start(new TemplateImpl("mySecretClass", "class Secret {}", DartLiveTemplateListener.GROUP)));
    // A template in another group that happens to share an abbreviation.
    assertEmpty(start(new TemplateImpl("iter", "for (;;) {}", "My templates")));
  }

  public void testAnalyticsIdFor() {
    // The group and the abbreviation decide, not the text: a user's edit of a shipped template is still reported.
    assertEquals(Optional.of("Dart.liveTemplate.sout"),
                 DartLiveTemplateListener.analyticsIdFor(new TemplateImpl("sout", "log();", DartLiveTemplateListener.GROUP)));
    assertEquals(Optional.empty(), DartLiveTemplateListener.analyticsIdFor(new TemplateImpl("other", "", DartLiveTemplateListener.GROUP)));
    assertEquals(Optional.empty(), DartLiveTemplateListener.analyticsIdFor(new TemplateImpl("sout", "", "Flutter")));
    assertEquals(Optional.empty(), DartLiveTemplateListener.analyticsIdFor(null));
  }

  /**
   * Starts {@code template} in the editor through the platform, as expanding it does, and returns the analytics events reported
   * meanwhile. So this also checks that the listener is registered.
   */
  private @NotNull List<AnalyticsData> start(@NotNull TemplateImpl template) {
    final List<AnalyticsData> events = new ArrayList<>();
    Analytics.withReportObserver(events::add, () -> {
      TemplateManager.getInstance(getProject()).startTemplate(myFixture.getEditor(), template);
      // End it, so the next one starts in an editor with no template in progress. (Ending a template with variables changes the
      // document, which needs a command, as the editor's own actions provide.)
      final TemplateState state = TemplateManagerImpl.getTemplateState(myFixture.getEditor());
      if (state != null) {
        WriteCommandAction.runWriteCommandAction(getProject(), () -> state.gotoEnd(false));
      }
    });
    return events;
  }
}
