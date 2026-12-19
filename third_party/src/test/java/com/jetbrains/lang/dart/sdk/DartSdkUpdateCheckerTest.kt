/*
 * Copyright 2026 The Chromium Authors. All rights reserved.
 * Use of this source code is governed by a BSD-style license that can be
 * found in the LICENSE file.
 */

package com.jetbrains.lang.dart.sdk

import com.intellij.notification.Notification
import com.intellij.notification.NotificationDisplayType
import com.intellij.notification.NotificationGroup
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.notification.Notifications
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.jetbrains.lang.dart.DartBundle
import com.jetbrains.lang.dart.DartSettingsAnalyticsService
import com.jetbrains.lang.dart.analytics.AnalyticsConstants
import com.jetbrains.lang.dart.analytics.AnalyticsData
import com.jetbrains.lang.dart.analytics.NotificationTesting.assertClickEvents
import com.jetbrains.lang.dart.analytics.NotificationTesting.clickAction
import com.jetbrains.lang.dart.util.DartTestUtils
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Verifies that [DartSdkUpdateChecker] posts SDK update notifications through the plugin's own
 * `"Dart SDK Update"` notification group instead of internal `UpdateChecker` (isolated in
 * `intellij.platform.ide.updateChecker` starting in IntelliJ Platform 2026.3), and that clicks on the
 * notification's actions report analytics events.
 */
class DartSdkUpdateCheckerTest : BasePlatformTestCase() {

  fun testDartSdkUpdateNotificationGroupRegistered() {
    val group = requireNotNull(
      NotificationGroupManager.getInstance().getNotificationGroup(DartSdkUpdateChecker.NOTIFICATION_GROUP_ID)
    ) {
      "Notification group '${DartSdkUpdateChecker.NOTIFICATION_GROUP_ID}' must be registered in plugin.xml"
    }
    assertEquals(DartSdkUpdateChecker.NOTIFICATION_GROUP_ID, group.displayId)
    assertEquals(NotificationDisplayType.STICKY_BALLOON, group.displayType)
    assertEquals(
      DartBundle.message("notification.group.dart.sdk.update"),
      NotificationGroup.getGroupTitle(DartSdkUpdateChecker.NOTIFICATION_GROUP_ID),
    )
  }

  fun testNotifySdkUpdateAvailableUsesDartSdkUpdateGroup() {
    val received = mutableListOf<Notification>()
    project.messageBus.connect(testRootDisposable).subscribe(
      Notifications.TOPIC,
      object : Notifications {
        override fun notify(notification: Notification) {
          received.add(notification)
        }
      },
    )

    try {
      DartSdkUpdateChecker.notifySdkUpdateAvailable(
        project,
        "3.14.0",
        "3.15.0",
        DartSdkUpdateChecker.SDK_STABLE_DOWNLOAD_URL,
      )

      assertSize(1, received)
      assertSdkUpdateNotification(received.single())
    } finally {
      received.forEach(Notification::expire)
    }
  }

  fun testClicksOnTheNotificationsActionsAreReported() {
    val service = DartSettingsAnalyticsService.getInstance(project)
    service.resetForTests() // The light project, and so this service, is shared with other tests.
    try {
      val events = CopyOnWriteArrayList<AnalyticsData>()
      service.reportEventForTests = { events.add(it) }
      DartTestUtils.configureDartSdk(module, testRootDisposable, false)
      // What the actions did, in place of opening a web page or the settings dialog.
      val ran = mutableListOf<String>()
      // One notification for each action: a click on either expires it.
      for (actionText in listOf(DartBundle.message("download.dart.sdk"), DartBundle.message("open.dart.settings"))) {
        val notification = DartSdkUpdateChecker.createSdkUpdateNotification(
          project, "3.14.0", "3.15.0", { ran += "download" }, { ran += "settings" })
        clickAction(notification, actionText)
        assertTrue(notification.isExpired)
      }
      PlatformTestUtil.waitWithEventsDispatching("The clicks weren't reported", { events.size >= 2 }, 10)

      assertEquals(listOf("download", "settings"), ran)
      // Not the SDK versions in the notification's text.
      assertClickEvents(
        DartSdkUpdateChecker.PLACE,
        setOf(AnalyticsConstants.DOWNLOAD_DART_SDK_ID, AnalyticsConstants.OPEN_DART_SETTINGS_ID),
        events,
      )
    }
    finally {
      service.resetForTests()
    }
  }

  private fun assertSdkUpdateNotification(notification: Notification) {
    assertEquals(DartSdkUpdateChecker.NOTIFICATION_GROUP_ID, notification.groupId)
    assertEquals(DartSdkUpdateChecker.NOTIFICATION_DISPLAY_ID, notification.displayId)
    assertEquals(NotificationType.INFORMATION, notification.type)
    assertEquals(DartBundle.message("dart.sdk.update.title"), notification.title)
    assertTrue("Expected available version in content: ${notification.content}", "3.15.0" in notification.content)
    assertTrue("Expected current version in content: ${notification.content}", "3.14.0" in notification.content)
    assertEquals(
      listOf(DartBundle.message("download.dart.sdk"), DartBundle.message("open.dart.settings")),
      notification.actions.map { it.templateText },
    )
  }
}
