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
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.jetbrains.lang.dart.DartBundle

/**
 * Verifies that [DartSdkUpdateChecker] posts SDK update notifications through the plugin's own
 * `"Dart SDK Update"` notification group instead of internal `UpdateChecker` (isolated in
 * `intellij.platform.ide.updateChecker` starting in IntelliJ Platform 2026.3).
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
