/*
 * Copyright 2026 The Chromium Authors. All rights reserved.
 * Use of this source code is governed by a BSD-style license that can be
 * found in the LICENSE file.
 */

package com.jetbrains.lang.dart.sdk

import com.intellij.ide.util.PropertiesComponent
import com.intellij.notification.Notification
import com.intellij.notification.NotificationDisplayType
import com.intellij.notification.NotificationGroup
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.notification.Notifications
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.roots.OrderRootType
import com.intellij.openapi.roots.libraries.Library
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.newvfs.impl.VfsRootAccess
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.jetbrains.lang.dart.DartBundle
import com.jetbrains.lang.dart.DartSettingsAnalyticsService
import com.jetbrains.lang.dart.analytics.AnalyticsConstants
import com.jetbrains.lang.dart.analytics.AnalyticsData
import com.jetbrains.lang.dart.analytics.NotificationTesting.assertClickEvents
import com.jetbrains.lang.dart.analytics.NotificationTesting.clickAction
import com.jetbrains.lang.dart.util.DartTestUtils
import java.lang.reflect.Proxy
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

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

  fun testMayBeCheckForSdkUpdateResolvesSdkOffEdtInsideReadAction() {
    DartTestUtils.configureDartSdk(module, testRootDisposable, false)
    val previousOption = DartSdkUpdateOption.getDartSdkUpdateOption()
    val previousLastCheck = PropertiesComponent.getInstance().getValue(DartSdkUpdateChecker.DART_LAST_SDK_CHECK_KEY)
    val received = CopyOnWriteArrayList<Notification>()
    project.messageBus.connect(testRootDisposable).subscribe(
      Notifications.TOPIC,
      object : Notifications {
        override fun notify(notification: Notification) {
          received.add(notification)
        }
      },
    )

    try {
      DartSdkUpdateOption.setDartSdkUpdateOption(DartSdkUpdateOption.Stable)
      PropertiesComponent.getInstance().unsetValue(DartSdkUpdateChecker.DART_LAST_SDK_CHECK_KEY)

      assertTrue("Test must invoke mayBeCheckForSdkUpdate from EDT", ApplicationManager.getApplication().isDispatchThread)

      val gate = CountDownLatch(1)
      val sdkProviderInvoked = AtomicBoolean(false)
      val sdkProviderOnEdt = AtomicBoolean(true)
      val sdkProviderHadReadAccess = AtomicBoolean(false)
      val fetcherInvoked = AtomicBoolean(false)

      val future = DartSdkUpdateChecker.mayBeCheckForSdkUpdate(
        project,
        { p ->
          gate.await(10, TimeUnit.SECONDS)
          sdkProviderOnEdt.set(ApplicationManager.getApplication().isDispatchThread)
          sdkProviderHadReadAccess.set(ApplicationManager.getApplication().isReadAccessAllowed)
          sdkProviderInvoked.set(true)
          DartSdk.getDartSdk(p)
        },
        {
          fetcherInvoked.set(true)
          DartSdkUpdateChecker.SdkUpdateInfo(DartSdkUpdateChecker.SDK_STABLE_DOWNLOAD_URL, "99.0.0")
        },
      )

      assertNotNull("Expected background task to be scheduled", future)
      assertFalse("DartSdk.getDartSdk must not be called synchronously on the EDT", sdkProviderInvoked.get())

      gate.countDown()
      future!!.get(10, TimeUnit.SECONDS)

      assertTrue(sdkProviderInvoked.get())
      assertFalse("DartSdk.getDartSdk must run off-EDT", sdkProviderOnEdt.get())
      assertTrue("DartSdk.getDartSdk must run inside a read action", sdkProviderHadReadAccess.get())
      assertTrue(fetcherInvoked.get())
      assertTrue(PropertiesComponent.getInstance().getLong(DartSdkUpdateChecker.DART_LAST_SDK_CHECK_KEY, 0) > 0)

      PlatformTestUtil.waitWithEventsDispatching("Expected SDK update notification on EDT", { received.isNotEmpty() }, 10)
      assertEquals(DartSdkUpdateChecker.NOTIFICATION_DISPLAY_ID, received.single().displayId)
    } finally {
      received.forEach(Notification::expire)
      DartSdkUpdateOption.setDartSdkUpdateOption(previousOption)
      restoreProperty(DartSdkUpdateChecker.DART_LAST_SDK_CHECK_KEY, previousLastCheck)
    }
  }

  fun testMayBeCheckForSdkUpdateSkipsFlutterEmbeddedDartSdk() {
    val previousOption = DartSdkUpdateOption.getDartSdkUpdateOption()
    val previousLastCheck = PropertiesComponent.getInstance().getValue(DartSdkUpdateChecker.DART_LAST_SDK_CHECK_KEY)
    val tempRoot = Files.createTempDirectory("flutter-sdk-test")
    VfsRootAccess.allowRootAccess(testRootDisposable, tempRoot.toRealPath().toString())
    try {
      val coreDir = tempRoot.resolve("bin/cache/dart-sdk/lib/core")
      Files.createDirectories(coreDir)
      Files.writeString(coreDir.resolve("core.dart"), "library dart.core;\n")
      Files.writeString(tempRoot.resolve("bin/cache/dart-sdk/version"), "3.14.0\n")
      val coreVFile = requireNotNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(coreDir))
      val libraryProxy = Proxy.newProxyInstance(
        Library::class.java.classLoader,
        arrayOf(Library::class.java),
      ) { _, method, args ->
        when (method.name) {
          "getFiles" -> if (args?.getOrNull(0) == OrderRootType.CLASSES) arrayOf(coreVFile) else emptyArray()
          else -> null
        }
      } as Library
      val flutterDartSdk = requireNotNull(DartSdk.getSdkByLibrary(libraryProxy))

      DartSdkUpdateOption.setDartSdkUpdateOption(DartSdkUpdateOption.Stable)
      PropertiesComponent.getInstance().unsetValue(DartSdkUpdateChecker.DART_LAST_SDK_CHECK_KEY)

      val fetcherInvoked = AtomicBoolean(false)
      val future = DartSdkUpdateChecker.mayBeCheckForSdkUpdate(
        project,
        { flutterDartSdk },
        {
          fetcherInvoked.set(true)
          null
        },
      )
      assertNotNull(future)
      future!!.get(10, TimeUnit.SECONDS)

      assertFalse("Flutter-embedded Dart SDK should not check dart-archive for updates", fetcherInvoked.get())
      assertEquals(0L, PropertiesComponent.getInstance().getLong(DartSdkUpdateChecker.DART_LAST_SDK_CHECK_KEY, 0))
    } finally {
      tempRoot.toFile().deleteRecursively()
      DartSdkUpdateOption.setDartSdkUpdateOption(previousOption)
      restoreProperty(DartSdkUpdateChecker.DART_LAST_SDK_CHECK_KEY, previousLastCheck)
    }
  }

  fun testMayBeCheckForSdkUpdateSkipsWhenNoDartSdk() {
    val previousOption = DartSdkUpdateOption.getDartSdkUpdateOption()
    val previousLastCheck = PropertiesComponent.getInstance().getValue(DartSdkUpdateChecker.DART_LAST_SDK_CHECK_KEY)
    try {
      DartSdkUpdateOption.setDartSdkUpdateOption(DartSdkUpdateOption.Stable)
      PropertiesComponent.getInstance().unsetValue(DartSdkUpdateChecker.DART_LAST_SDK_CHECK_KEY)

      val fetcherInvoked = AtomicBoolean(false)
      val future = DartSdkUpdateChecker.mayBeCheckForSdkUpdate(
        project,
        { null },
        {
          fetcherInvoked.set(true)
          null
        },
      )
      assertNotNull(future)
      future!!.get(10, TimeUnit.SECONDS)

      assertFalse("Update fetcher should not be called when no Dart SDK is configured", fetcherInvoked.get())
      assertEquals(0L, PropertiesComponent.getInstance().getLong(DartSdkUpdateChecker.DART_LAST_SDK_CHECK_KEY, 0))
    } finally {
      DartSdkUpdateOption.setDartSdkUpdateOption(previousOption)
      restoreProperty(DartSdkUpdateChecker.DART_LAST_SDK_CHECK_KEY, previousLastCheck)
    }
  }

  private fun restoreProperty(key: String, previousValue: String?) {
    if (previousValue == null) {
      PropertiesComponent.getInstance().unsetValue(key)
    } else {
      PropertiesComponent.getInstance().setValue(key, previousValue)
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
