// Copyright 2026 The Chromium Authors. All rights reserved.
// Use of this source code is governed by a BSD-style license that can be found in the LICENSE file.
package com.jetbrains.lang.dart.ide.runner.server;

import com.intellij.openapi.actionSystem.ActionManager;
import com.intellij.openapi.actionSystem.ActionUiKind;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.CommonDataKeys;
import com.intellij.openapi.actionSystem.impl.SimpleDataContext;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.jetbrains.lang.dart.analytics.Analytics;
import com.jetbrains.lang.dart.analytics.AnalyticsData;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * Checks the analytics event sent by the "Open Dart DevTools" button of run and debug consoles.
 */
public class OpenDartObservatoryUrlActionTest extends BasePlatformTestCase {

  private static final String VM_SERVICE_URL = "http://127.0.0.1:8181/aBcD1234=/";

  private final List<String> openedUrls = new ArrayList<>();

  public void testClickReportsWithTheExplicitId() {
    final AnAction action = createAction(VM_SERVICE_URL);
    // Consoles create their own instances, which aren't registered with the ActionManager.
    assertNull(ActionManager.getInstance().getId(action));

    final AnalyticsData event = assertOneElement(click(action, "RunnerToolbar"));

    assertEquals(OpenDartObservatoryUrlAction.ID, event.getId());
    assertEquals("action", event.getData().get("type"));
    assertEquals("RunnerToolbar", event.getData().get("place"));
    assertSize(1, openedUrls);
  }

  public void testEventNeverCarriesTheUrl() {
    final AnalyticsData event = assertOneElement(click(createAction(VM_SERVICE_URL), "RunnerToolbar"));

    for (Object value : event.getData().values()) {
      final String text = String.valueOf(value);
      assertFalse(text, text.contains("8181") || text.contains("aBcD1234"));
    }
  }

  public void testClickBeforeTheUrlIsKnownReportsNothing() {
    assertEmpty(click(createAction(null), "RunnerToolbar"));

    assertEmpty(openedUrls);
  }

  private @NotNull AnAction createAction(@Nullable String url) {
    return new OpenDartObservatoryUrlAction(url, () -> true) {
      @Override
      void openUrl(@NotNull String urlToOpen) {
        openedUrls.add(urlToOpen);
      }
    };
  }

  private @NotNull List<AnalyticsData> click(@NotNull AnAction action, @NotNull String place) {
    final AnActionEvent event = AnActionEvent.createEvent(
      action, SimpleDataContext.getSimpleContext(CommonDataKeys.PROJECT, getProject()), null, place, ActionUiKind.NONE, null);
    final List<AnalyticsData> events = new ArrayList<>();
    Analytics.withReportObserver(events::add, () -> action.actionPerformed(event));
    return events;
  }
}
