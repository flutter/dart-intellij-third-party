/*
 * Copyright 2026 The Chromium Authors. All rights reserved.
 * Use of this source code is governed by a BSD-style license that can be
 * found in the LICENSE file.
 */

package com.jetbrains.lang.dart.pubServer

import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.jetbrains.lang.dart.DartBundle
import com.jetbrains.lang.dart.analytics.NotificationTesting.assertClickEvents
import com.jetbrains.lang.dart.analytics.NotificationTesting.awaitEvents
import com.jetbrains.lang.dart.analytics.NotificationTesting.clickAction
import com.jetbrains.lang.dart.analytics.NotificationTesting.collectClickEvents
import com.jetbrains.lang.dart.util.DartTestUtils

/** A click on the action of the notification about the webdev server's output reports an action event. */
class PubServerNotificationAnalyticsTest : BasePlatformTestCase() {

  fun testOpenDartWebdevServerIsReported() {
    val events = collectClickEvents(project, testRootDisposable)
    // Dart support is usable, so the click is reported at once.
    DartTestUtils.configureDartSdk(module, testRootDisposable, false)
    // In place of opening the Dart Webdev tool window, which the test IDE doesn't have.
    var opened = 0
    val notification = PubServerService.createOutputNotification(project, true) { opened++ }
    assertEquals(DartBundle.message("dart.webdev.server.output.contains.errors"), notification.content)

    clickAction(notification, DartBundle.message("open.dart.webdev.server.action.text"))
    awaitEvents(events, 1)

    assertEquals(1, opened)
    assertTrue(notification.isExpired)
    assertClickEvents(PubServerService.OUTPUT_NOTIFICATION_PLACE, setOf(PubServerService.OPEN_WEBDEV_ID), events)
  }
}
