// Copyright 2026 The Chromium Authors. All rights reserved.
// Use of this source code is governed by a BSD-style license that can be found in the LICENSE file.
package com.jetbrains.lang.dart.ide.runner.actions;

import com.intellij.openapi.actionSystem.ActionManager;
import com.intellij.openapi.actionSystem.ActionPlaces;
import com.intellij.openapi.actionSystem.ActionUiKind;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.CommonDataKeys;
import com.intellij.openapi.actionSystem.impl.SimpleDataContext;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.jetbrains.lang.dart.analytics.Analytics;
import com.jetbrains.lang.dart.analytics.AnalyticsData;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Checks the analytics event sent by the debugger's "Drop Frame (Dart)" button.
 */
public class DartPopFrameActionTest extends BasePlatformTestCase {

  private int droppedFrames;

  public void testDroppingAFrameReportsWithTheExplicitId() {
    // Debug sessions create their own instances, which aren't registered with the ActionManager.
    assertNull(ActionManager.getInstance().getId(new DartPopFrameAction()));

    final AnalyticsData event = assertOneElement(click(actionWithAFrameToDrop()));

    assertEquals(DartPopFrameAction.ID, event.getId());
    assertEquals("action", event.getData().get("type"));
    assertEquals(ActionPlaces.DEBUGGER_TOOLBAR, event.getData().get("place"));
    // Nothing else: not the frame.
    assertEquals(Set.of("id", "type", "place"), event.getData().keySet());
    assertSame(getProject(), event.getProject());
    assertEquals(1, droppedFrames);
  }

  public void testAClickWithNoFrameToDropReportsNothing() {
    // The action as it is: this project has no debug session.
    assertEmpty(click(new DartPopFrameAction()));
  }

  /** The action, with a frame to drop in place of a debug session's. */
  private @NotNull AnAction actionWithAFrameToDrop() {
    return new DartPopFrameAction() {
      @Override
      boolean dropCurrentFrame(@NotNull AnActionEvent e) {
        droppedFrames++;
        return true;
      }
    };
  }

  private @NotNull List<AnalyticsData> click(@NotNull AnAction action) {
    final AnActionEvent event = AnActionEvent.createEvent(
      action, SimpleDataContext.getSimpleContext(CommonDataKeys.PROJECT, getProject()), null, ActionPlaces.DEBUGGER_TOOLBAR,
      ActionUiKind.NONE, null);
    final List<AnalyticsData> events = new ArrayList<>();
    Analytics.withReportObserver(events::add, () -> action.actionPerformed(event));
    return events;
  }
}
