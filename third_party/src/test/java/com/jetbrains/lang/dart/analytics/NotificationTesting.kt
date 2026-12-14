/*
 * Copyright 2026 The Chromium Authors. All rights reserved.
 * Use of this source code is governed by a BSD-style license that can be
 * found in the LICENSE file.
 */

package com.jetbrains.lang.dart.analytics

import com.intellij.notification.Notification
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionUiKind
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.PlatformTestUtil
import com.jetbrains.lang.dart.DartSettingsAnalyticsService
import org.junit.Assert.assertEquals
import java.util.concurrent.CopyOnWriteArrayList

/** Helpers for tests of the analytics events reported by clicks on a notification's actions. */
object NotificationTesting {
  /**
   * Returns a list that collects the click events reported in [project], from now until [disposable] is disposed.
   * Clicks are reported through [DartSettingsAnalyticsService], once Dart support is usable in the project.
   */
  fun collectClickEvents(project: Project, disposable: Disposable): List<AnalyticsData> {
    val service = DartSettingsAnalyticsService.getInstance(project)
    service.resetForTests() // The light project, and so this service, is shared with other tests.
    val events = CopyOnWriteArrayList<AnalyticsData>()
    service.reportEventForTests = { events.add(it) }
    Disposer.register(disposable) { service.resetForTests() }
    return events
  }

  /** Waits until [events] has [count] events, dispatching EDT events meanwhile. */
  fun awaitEvents(events: List<AnalyticsData>, count: Int) {
    PlatformTestUtil.waitWithEventsDispatching("The clicks weren't reported", { events.size >= count }, 10)
  }

  /**
   * Runs the action of [notification] with the given text, as a click on it does.
   *
   * This calls the action's `actionPerformed` directly: a real click goes through the platform, which first checks that
   * the action is enabled.
   */
  fun clickAction(notification: Notification, actionText: String) {
    val action = notification.actions.single { it.templateText == actionText }
    // A NotificationAction finds its notification in the event's data.
    val context = SimpleDataContext.getSimpleContext(Notification.KEY, notification)
    action.actionPerformed(AnActionEvent.createEvent(action, context, null, "test", ActionUiKind.NONE, null))
  }

  /**
   * Checks that [events] are action events with the given [place], one for each of [ids] (in any order), and with no
   * other fields.
   */
  fun assertClickEvents(place: String, ids: Set<String>, events: List<AnalyticsData>) {
    assertEquals(ids, events.map { it.id }.toSet())
    assertEquals(ids.size, events.size)
    for (event in events) {
      assertEquals(mapOf("id" to event.id, "type" to "action", "place" to place), event.data)
    }
  }
}
