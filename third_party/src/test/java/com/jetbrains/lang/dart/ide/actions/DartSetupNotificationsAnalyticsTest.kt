/*
 * Copyright 2026 The Chromium Authors. All rights reserved.
 * Use of this source code is governed by a BSD-style license that can be
 * found in the LICENSE file.
 */

package com.jetbrains.lang.dart.ide.actions

import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.ui.EditorNotificationPanel
import com.intellij.ui.HyperlinkLabel
import com.intellij.util.ui.UIUtil
import com.jetbrains.lang.dart.DartBundle
import com.jetbrains.lang.dart.DartSettingsAnalyticsService
import com.jetbrains.lang.dart.analytics.AnalyticsConstants
import com.jetbrains.lang.dart.analytics.AnalyticsData
import com.jetbrains.lang.dart.analytics.NotificationTesting.assertClickEvents
import com.jetbrains.lang.dart.analytics.NotificationTesting.clickAction
import com.jetbrains.lang.dart.sdk.DartSdk
import com.jetbrains.lang.dart.util.DartTestUtils
import kotlinx.coroutines.Job
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Clicks on the links of the banners about the Dart SDK and Dart support, and of the "Dart support enabled"
 * notification, report action events once Dart support is usable.
 */
class DartSetupNotificationsAnalyticsTest : BasePlatformTestCase() {
  private val events = CopyOnWriteArrayList<AnalyticsData>()

  /** What the links did, in place of opening a web page or the settings dialog. */
  private val ran = mutableListOf<String>()
  private lateinit var service: DartSettingsAnalyticsService

  override fun setUp() {
    super.setUp()
    service = DartSettingsAnalyticsService.getInstance(project)
    service.resetForTests() // The light project, and so this service, is shared with other tests.
    service.reportEventForTests = { events.add(it) }
  }

  override fun tearDown() {
    try {
      service.resetForTests()
    }
    finally {
      super.tearDown()
    }
  }

  fun testNoSdkBannerClicksAreReportedOnceDartSupportIsUsable() {
    // The banner is shown when there is no Dart SDK: its clicks can't be delivered yet.
    assertNull(DartSdk.getDartSdk(project))
    val place = DartEditorNotificationsProvider.NO_SDK_PLACE
    val panel = DartEditorNotificationsProvider.createSdkPanel(
      fileEditor(), project, "No Dart SDK", place, { ran += "download" }, { ran += "settings" })

    click(panel, DartBundle.message("download.dart.sdk"))
    click(panel, DartBundle.message("open.dart.settings"))
    join(service.reportIfNeeded())

    assertEquals(listOf("download", "settings"), ran)
    assertEmpty(events)

    // As when the user then sets up an SDK and enables Dart support.
    DartTestUtils.configureDartSdk(module, testRootDisposable, false)
    awaitEvents(2)

    assertClickEvents(
      place, setOf(AnalyticsConstants.DOWNLOAD_DART_SDK_ID, AnalyticsConstants.OPEN_DART_SETTINGS_ID), events)
    assertSame(project, events.first().project)
  }

  fun testSdkBannerClicksAreReportedWithTheGivenPlace() {
    // (Which place the provider gives the banner, for no SDK or an old one, isn't tested: that needs an old SDK.)
    DartTestUtils.configureDartSdk(module, testRootDisposable, false)
    val place = DartEditorNotificationsProvider.OLD_SDK_PLACE
    val panel = DartEditorNotificationsProvider.createSdkPanel(
      fileEditor(), project, "The Dart SDK is too old", place, { ran += "download" }, { ran += "settings" })

    click(panel, DartBundle.message("download.dart.sdk"))
    awaitEvents(1)

    assertEquals(listOf("download"), ran)
    assertClickEvents(place, setOf(AnalyticsConstants.DOWNLOAD_DART_SDK_ID), events)
  }

  fun testEnableDartSupportBannerClicksAreReported() {
    DartTestUtils.configureDartSdk(module, testRootDisposable, false)
    val panel = DartEditorNotificationsProvider.createEnableDartSupportPanel(
      fileEditor(), module, { ran += "enable" }, { ran += "settings" })

    click(panel, DartBundle.message("enable.dart.support"))
    click(panel, DartBundle.message("open.dart.settings"))
    awaitEvents(2)

    assertEquals(listOf("enable", "settings"), ran)
    assertClickEvents(
      DartEditorNotificationsProvider.SUPPORT_NOT_ENABLED_PLACE,
      setOf(AnalyticsConstants.ENABLE_DART_SUPPORT_ID, AnalyticsConstants.OPEN_DART_SETTINGS_ID),
      events,
    )
  }

  fun testDartSupportEnabledNotificationClickIsReported() {
    DartTestUtils.configureDartSdk(module, testRootDisposable, false)
    val notification = DartEditorNotificationsProvider.createSupportEnabledNotification(
      project, "Dart support enabled", "Dart SDK: 3.15.0") { ran += "settings" }

    clickAction(notification, DartBundle.message("open.dart.settings"))
    awaitEvents(1)

    assertEquals(listOf("settings"), ran)
    // Not the SDK version in the notification's text.
    assertClickEvents(
      DartEditorNotificationsProvider.SUPPORT_ENABLED_PLACE, setOf(AnalyticsConstants.OPEN_DART_SETTINGS_ID), events)
  }

  private fun fileEditor(): FileEditor {
    myFixture.configureByText("main.dart", "")
    return requireNotNull(FileEditorManager.getInstance(project).getSelectedEditor(myFixture.file.virtualFile))
  }

  private fun click(panel: EditorNotificationPanel, linkText: String) {
    UIUtil.findComponentsOfType(panel, HyperlinkLabel::class.java).single { it.text == linkText }.doClick()
  }

  private fun awaitEvents(count: Int) {
    PlatformTestUtil.waitWithEventsDispatching("The clicks weren't reported", { events.size >= count }, 10)
  }

  /** Waits for the report job, dispatching EDT events (blocking the EDT could deadlock with its read action). */
  private fun join(job: Job?) {
    if (job == null) return
    PlatformTestUtil.waitWithEventsDispatching("The report job didn't finish", { job.isCompleted }, 10)
  }
}
