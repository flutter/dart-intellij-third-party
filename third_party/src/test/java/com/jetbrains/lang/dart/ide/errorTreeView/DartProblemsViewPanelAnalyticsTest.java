// Copyright 2026 The Chromium Authors. All rights reserved.
// Use of this source code is governed by a BSD-style license that can be found in the LICENSE file.
package com.jetbrains.lang.dart.ide.errorTreeView;

import com.intellij.openapi.actionSystem.ActionToolbar;
import com.intellij.openapi.actionSystem.ActionUiKind;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.CommonDataKeys;
import com.intellij.openapi.actionSystem.DefaultActionGroup;
import com.intellij.openapi.actionSystem.impl.SimpleDataContext;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.intellij.ui.UIBundle;
import com.intellij.util.containers.ContainerUtil;
import com.jetbrains.lang.dart.DartBundle;
import com.jetbrains.lang.dart.analytics.Analytics;
import com.jetbrains.lang.dart.analytics.AnalyticsData;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Checks the analytics events sent by the Dart Analysis tool window's own toolbar actions.
 */
public class DartProblemsViewPanelAnalyticsTest extends BasePlatformTestCase {

  public void testGroupBySeverityToggleReports() {
    // Its own helper, so the test doesn't change the project's stored Dart Analysis view settings.
    final DartProblemsPresentationHelper presentationHelper = new DartProblemsPresentationHelper(getProject());
    final boolean wasGroupedBySeverity = presentationHelper.isGroupBySeverity();
    final DartProblemsViewPanel panel = new DartProblemsViewPanel(getProject(), presentationHelper);
    final AnAction toggle = findToolbarAction(panel, DartBundle.message("group.by.severity"));

    final AnalyticsData event = assertOneElement(click(toggle, "DartProblemsView"));

    assertEquals(DartProblemsViewPanel.GROUP_BY_SEVERITY_ACTION_ID, event.getId());
    assertEquals("action", event.getData().get("type"));
    assertEquals("DartProblemsView", event.getData().get("place"));
    assertEquals(!wasGroupedBySeverity, presentationHelper.isGroupBySeverity());
  }

  public void testAutoscrollToSourceToggleReportsTheNewState() {
    // Its own helper, so the test doesn't change the project's stored Dart Analysis view settings.
    final DartProblemsPresentationHelper presentationHelper = new DartProblemsPresentationHelper(getProject());
    final boolean wasAutoScrolling = presentationHelper.isAutoScrollToSource();
    final DartProblemsViewPanel panel = new DartProblemsViewPanel(getProject(), presentationHelper);
    // The platform's own toggle: the panel reports from the handler that it calls.
    final AnAction toggle = findToolbarAction(panel, UIBundle.message("autoscroll.to.source.action.name"));

    // Switched one way, then back.
    for (final boolean enabled : new boolean[]{!wasAutoScrolling, wasAutoScrolling}) {
      final AnalyticsData event = assertOneElement(click(toggle, "DartProblemsView"));

      // Exact keys: nothing about the problems or their files.
      assertEquals(Map.of("id", DartProblemsViewPanel.AUTOSCROLL_TO_SOURCE_ACTION_ID,
                          "type", "action",
                          "place", "DartProblemsView",
                          "enabled", enabled),
                   event.getData());
      assertSame(getProject(), event.getProject());
      assertEquals(enabled, presentationHelper.isAutoScrollToSource());
    }
  }

  private static @NotNull AnAction findToolbarAction(@NotNull DartProblemsViewPanel panel, @NotNull String text) {
    final ActionToolbar toolbar = (ActionToolbar)panel.getToolbar();
    assertNotNull(toolbar);
    final AnAction[] actions = ((DefaultActionGroup)toolbar.getActionGroup()).getChildActionsOrStubs();
    final AnAction action = ContainerUtil.find(actions, candidate -> text.equals(candidate.getTemplateText()));
    assertNotNull(text, action);
    return action;
  }

  private @NotNull List<AnalyticsData> click(@NotNull AnAction action, @NotNull String place) {
    final AnActionEvent event = AnActionEvent.createEvent(
      action, SimpleDataContext.getSimpleContext(CommonDataKeys.PROJECT, getProject()), null, place, ActionUiKind.NONE, null);
    final List<AnalyticsData> events = new ArrayList<>();
    Analytics.withReportObserver(events::add, () -> action.actionPerformed(event));
    return events;
  }
}
