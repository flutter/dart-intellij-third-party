/*
 * Copyright 2026 The Chromium Authors. All rights reserved.
 * Use of this source code is governed by a BSD-style license that can be
 * found in the LICENSE file.
 */

package com.jetbrains.lang.dart.analyzer

import com.intellij.notification.NotificationType
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.jetbrains.lang.dart.DartBundle
import com.jetbrains.lang.dart.analytics.AnalyticsData
import com.jetbrains.lang.dart.analytics.NotificationTesting.assertClickEvents
import com.jetbrains.lang.dart.analytics.NotificationTesting.awaitEvents
import com.jetbrains.lang.dart.analytics.NotificationTesting.clickAction
import com.jetbrains.lang.dart.analytics.NotificationTesting.collectClickEvents
import com.jetbrains.lang.dart.util.DartTestUtils

/**
 * Clicks on the actions of the notifications about the analysis server (an error it reported, a question it asks)
 * report action events, without the notifications' text.
 */
class DartAnalysisServerNotificationsAnalyticsTest : BasePlatformTestCase() {
  private lateinit var events: List<AnalyticsData>

  override fun setUp() {
    super.setUp()
    events = collectClickEvents(project, testRootDisposable)
    // Dart support is usable, so a click is reported at once.
    DartTestUtils.configureDartSdk(module, testRootDisposable, false)
  }

  fun testViewDetailsOnAnAnalysisIssueIsReported() {
    // In place of writing the details to a file and opening it.
    var viewed = 0
    val notification = DartAnalysisServerErrorHandler.createIssueNotification(
      project, "Dart analysis issue: failed to read /home/me/secret_project/lib/main.dart", true) { viewed++ }

    clickAction(notification, DartBundle.message("notification.view.details.action.text"))
    awaitEvents(events, 1)

    assertEquals(1, viewed)
    // Not the error's text.
    assertClickEvents(
      DartAnalysisServerErrorHandler.PLACE, setOf(DartAnalysisServerErrorHandler.VIEW_DETAILS_ID), events)
    assertSame(project, events.single().project)
  }

  fun testAnAnswerToTheAnalysisServersQuestionIsReportedWithoutItsText() {
    val answers = mutableListOf<String?>()
    // (No '_' or '&' in the labels: an action's text takes the first one as a mnemonic marker, and drops it.)
    val notification = createServerMessageNotification(
      project,
      "Enable the new lints for my secret package?",
      NotificationType.INFORMATION,
      listOf("Enable for my secret package", "Not now"),
    ) { answers += it }

    clickAction(notification, "Enable for my secret package")
    awaitEvents(events, 1)

    assertEquals(listOf("Enable for my secret package"), answers)
    assertTrue(notification.isExpired)
    // One fixed id, whichever action it was: the message and the labels come from the server.
    assertClickEvents(SERVER_MESSAGE_PLACE, setOf(SERVER_MESSAGE_ACTION_ID), events)
  }
}
