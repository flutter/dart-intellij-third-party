/*
 * Copyright 2026 The Chromium Authors. All rights reserved.
 * Use of this source code is governed by a BSD-style license that can be
 * found in the LICENSE file.
 */

package com.jetbrains.lang.dart.ide.errorTreeView

import com.intellij.notification.Notification
import com.intellij.notification.NotificationDisplayType
import com.intellij.notification.Notifications
import com.intellij.notification.NotificationsConfiguration
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.jetbrains.lang.dart.DartBundle
import com.jetbrains.lang.dart.analytics.AnalyticsConstants
import com.jetbrains.lang.dart.analytics.AnalyticsData
import com.jetbrains.lang.dart.analytics.NotificationTesting.assertClickEvents
import com.jetbrains.lang.dart.analytics.NotificationTesting.awaitEvents
import com.jetbrains.lang.dart.analytics.NotificationTesting.clickAction
import com.jetbrains.lang.dart.analytics.NotificationTesting.collectClickEvents
import com.jetbrains.lang.dart.util.DartTestUtils

/**
 * Clicks on the actions of the notification about analysis errors, shown when a launch finds some, report action
 * events.
 */
class DartProblemsViewNotificationAnalyticsTest : BasePlatformTestCase() {
  private lateinit var events: List<AnalyticsData>
  private lateinit var problemsView: DartProblemsView

  /** Every notification shown in the project during the test. */
  private val shown = mutableListOf<Notification>()

  override fun setUp() {
    super.setUp()
    events = collectClickEvents(project, testRootDisposable)
    // Dart support is usable, so a click is reported at once.
    DartTestUtils.configureDartSdk(module, testRootDisposable, false)
    problemsView = DartProblemsView.getInstance(project)
    problemsView.resetNotificationsForTests() // The light project, and so this service, is shared with other tests.
    project.messageBus.connect(testRootDisposable).subscribe(
      Notifications.TOPIC,
      object : Notifications {
        override fun notify(notification: Notification) {
          shown.add(notification)
        }
      },
    )
  }

  override fun tearDown() {
    try {
      shown.forEach(Notification::expire)
      if (::problemsView.isInitialized) problemsView.resetNotificationsForTests()
    }
    catch (e: Throwable) {
      addSuppressedException(e)
    }
    finally {
      super.tearDown()
    }
  }

  fun testOpenDartAnalysisIsReported() {
    val notification = showLaunchErrorsNotification()

    clickAction(notification, DartBundle.message("notification.open.dart.analysis.action.text"))
    awaitEvents(events, 1)

    assertTrue(notification.isExpired)
    // Not the notification's text.
    assertClickEvents(DartProblemsView.NOTIFICATION_PLACE, setOf(DartProblemsView.OPEN_ANALYSIS_ID), events)
  }

  fun testDontShowForThisSessionIsReported() {
    val notification = showLaunchErrorsNotification()

    clickAction(notification, DartBundle.message("notification.don.t.show.for.this.session.action.text"))
    awaitEvents(events, 1)

    assertTrue(notification.isExpired)
    // Not the notification's text.
    assertClickEvents(DartProblemsView.NOTIFICATION_PLACE, setOf(AnalyticsConstants.NOTIFICATION_DISMISS_ID), events)
    assertSame(project, events.single().project)
    // The link still does its job: the notification isn't shown again in this session.
    val shownBefore = shown.size
    problemsView.showErrorNotification("", "Analysis issues again.", null, true)
    assertEquals(shownBefore, shown.size)
  }

  fun testNeverShowAgainIsReported() {
    val notification = showLaunchErrorsNotification()
    val configuration = NotificationsConfiguration.getNotificationsConfiguration()
    val displayTypeBefore = configuration.getDisplayType(notification.groupId)
    try {
      clickAction(notification, DartBundle.message("notification.never.show.again.action.text"))
      awaitEvents(events, 1)

      assertTrue(notification.isExpired)
      assertClickEvents(DartProblemsView.NOTIFICATION_PLACE, setOf(AnalyticsConstants.NOTIFICATION_DISABLE_ID), events)
      // The link still does its job: the notification group is turned off.
      assertEquals(NotificationDisplayType.NONE, configuration.getDisplayType(notification.groupId))
    }
    finally {
      // The setting belongs to the IDE, not the project: put it back for other tests.
      configuration.setDisplayType(notification.groupId, displayTypeBefore)
    }
  }

  /** Shows the notification as `DartExecutionHelper` does when a launch finds analysis errors. */
  private fun showLaunchErrorsNotification(): Notification {
    problemsView.showErrorNotification("", "Analysis issues may affect the execution of 'secret.dart'.", null, true)
    return shown.last()
  }
}
