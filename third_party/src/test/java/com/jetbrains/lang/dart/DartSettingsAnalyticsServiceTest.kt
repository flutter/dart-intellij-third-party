/*
 * Copyright 2026 The Chromium Authors. All rights reserved.
 * Use of this source code is governed by a BSD-style license that can be
 * found in the LICENSE file.
 */

package com.jetbrains.lang.dart

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.newvfs.impl.VfsRootAccess
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.jetbrains.lang.dart.DartSettingsAnalyticsService.AnalyticsState
import com.jetbrains.lang.dart.analytics.AnalyticsConstants
import com.jetbrains.lang.dart.analytics.AnalyticsData
import com.jetbrains.lang.dart.analytics.ProjectWizardData
import com.jetbrains.lang.dart.sdk.DartSdk
import com.jetbrains.lang.dart.sdk.DartSdkLibUtil
import com.jetbrains.lang.dart.util.DartTestUtils
import kotlinx.coroutines.Job
import java.util.concurrent.ConcurrentLinkedDeque
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/** [DartSettingsAnalyticsService] reports the settings event once per session, as soon as Dart support is usable. */
class DartSettingsAnalyticsServiceTest : BasePlatformTestCase() {
  private val reports = CopyOnWriteArrayList<SettingsReportInfo>()
  private val events = CopyOnWriteArrayList<AnalyticsData>()
  private lateinit var service: DartSettingsAnalyticsService

  override fun setUp() {
    super.setUp()
    service = DartSettingsAnalyticsService.getInstance(project)
    service.resetForTests() // The light project, and so this service, is shared with other tests.
  }

  override fun tearDown() {
    try {
      service.resetForTests()
    }
    finally {
      super.tearDown()
    }
  }

  fun testDoesNothingWithoutDartSupport() {
    assertNull(DartSdk.getDartSdk(project))
    service.reportForTests = { reports.add(it) }

    join(service.reportIfNeeded())

    assertEmpty(reports)
  }

  fun testACallWithoutDartSupportDoesNotUseUpTheReport() {
    service.reportForTests = { reports.add(it) }
    join(service.reportIfNeeded())

    DartTestUtils.configureDartSdk(module, testRootDisposable, false)
    PlatformTestUtil.waitWithEventsDispatching("The settings event wasn't reported", { reports.isNotEmpty() }, 10)
    join(service.reportIfNeeded())

    assertSize(1, reports)
  }

  fun testReportsWhenDartSupportIsEnabledAfterOpen() {
    service.reportForTests = { reports.add(it) }

    // Fires DartWorkspaceModelChangeListener, as when Dart support is enabled in Settings after the project opens.
    DartTestUtils.configureDartSdk(module, testRootDisposable, false)

    PlatformTestUtil.waitWithEventsDispatching("The settings event wasn't reported", { reports.isNotEmpty() }, 10)
    val info = reports.single()
    assertTrue(info.dartSupportEnabled)
    assertEquals(DartSdk.getDartSdk(project)?.version, info.sdkVersion)
  }

  fun testReportsWhenTheDartSdkLibraryAppearsAfterTheDependency() {
    service.reportForTests = { reports.add(it) }
    VfsRootAccess.allowRootAccess(testRootDisposable, DartTestUtils.BASE_TEST_DATA_PATH)

    // As in the Flutter project wizard: the module depends on "Dart SDK" before the library exists.
    ApplicationManager.getApplication().runWriteAction {
      Disposer.register(testRootDisposable, DartSdkLibUtil.enableDartSdkAndReturnUndoingDisposable(module))
    }
    ApplicationManager.getApplication().runWriteAction {
      Disposer.register(testRootDisposable,
                        DartSdkLibUtil.configureDartSdkAndReturnUndoingDisposable(project, DartTestUtils.SDK_HOME_PATH))
    }

    PlatformTestUtil.waitWithEventsDispatching("The settings event wasn't reported", { reports.isNotEmpty() }, 10)
    assertSize(1, reports)
  }

  fun testReportsAtMostOnce() {
    DartTestUtils.configureDartSdk(module, testRootDisposable, false)
    service.reportForTests = { reports.add(it) }

    join(*Array(5) { service.reportIfNeeded() })
    join(service.reportIfNeeded())

    assertSize(1, reports)
  }

  fun testDoesNothingInTestsWithoutAHook() {
    DartTestUtils.configureDartSdk(module, testRootDisposable, false)

    assertNull(service.reportIfNeeded())
  }

  fun testAnEventWaitsUntilDartSupportIsUsable() {
    service.reportEventForTests = { events.add(it) }
    val event = someEvent()

    join(service.reportWhenUsable(event))
    assertEmpty(events)

    // Fires DartWorkspaceModelChangeListener, which reports the waiting event.
    DartTestUtils.configureDartSdk(module, testRootDisposable, false)
    PlatformTestUtil.waitWithEventsDispatching("The event wasn't reported", { events.isNotEmpty() }, 10)
    join(service.reportIfNeeded())

    assertSame(event, events.single())
  }

  fun testAnEventIsReportedAtOnceWhenDartSupportIsUsable() {
    DartTestUtils.configureDartSdk(module, testRootDisposable, false)
    service.reportEventForTests = { events.add(it) }
    val event = someEvent()

    join(service.reportWhenUsable(event))
    join(service.reportIfNeeded())

    assertSame(event, events.single())
  }

  fun testEventsNeitherUseUpNorRepeatTheSettingsReport() {
    DartTestUtils.configureDartSdk(module, testRootDisposable, false)
    service.reportForTests = { reports.add(it) }
    service.reportEventForTests = { events.add(it) }

    join(service.reportWhenUsable(someEvent()))
    join(service.reportWhenUsable(someEvent()))

    assertSize(1, reports)
    assertSize(2, events)
  }

  fun testAnEventIsNotKeptInTestsWithoutAHook() {
    assertNull(service.reportWhenUsable(someEvent()))

    service.reportEventForTests = { events.add(it) }
    DartTestUtils.configureDartSdk(module, testRootDisposable, false)
    join(service.reportIfNeeded())

    assertEmpty(events)
  }

  fun testAnEventTriesAgainWhileTheAnalyticsConfigurationIsStillResolving() {
    DartTestUtils.configureDartSdk(module, testRootDisposable, false)
    service.reportForTests = { reports.add(it) }
    service.reportEventForTests = { events.add(it) }
    service.unresolvedRetryDelayMs = 1
    // Still resolving at the first look, resolved (and enabled) at the second.
    val states = ConcurrentLinkedDeque(listOf(AnalyticsState.UNRESOLVED, AnalyticsState.ENABLED))
    service.configurationForTests = { states.removeFirst() }
    val event = someEvent()

    // No other call is needed: a project created without a template gets none.
    join(service.reportWhenUsable(event))

    assertSame(event, events.single())
    assertEmpty(states)
    // The settings event had its one attempt, as before.
    assertEmpty(reports)
  }

  fun testAnEventStopsTryingAndWaitsForALaterCall() {
    DartTestUtils.configureDartSdk(module, testRootDisposable, false)
    service.reportEventForTests = { events.add(it) }
    service.unresolvedRetryDelayMs = 1
    val looks = AtomicInteger()
    service.configurationForTests = { looks.incrementAndGet(); AnalyticsState.UNRESOLVED }
    val event = someEvent()

    join(service.reportWhenUsable(event))
    assertEmpty(events)
    assertEquals(1 + DartSettingsAnalyticsService.UNRESOLVED_RETRIES, looks.get())

    // A later call, as after a new project's first `pub get`: the configuration has resolved by now.
    service.configurationForTests = { AnalyticsState.ENABLED }
    join(service.reportIfNeeded())

    assertSame(event, events.single())
  }

  fun testAnEventIsDroppedWhenAnalyticsAreOff() {
    DartTestUtils.configureDartSdk(module, testRootDisposable, false)
    service.reportEventForTests = { events.add(it) }
    service.configurationForTests = { AnalyticsState.SUPPRESSED }

    join(service.reportWhenUsable(someEvent()))
    service.configurationForTests = { AnalyticsState.ENABLED }
    join(service.reportIfNeeded())

    assertEmpty(events)
  }

  fun testAnalyticsStateAfterTheWaitForTheConfiguration() {
    // Not suppressed: the configuration resolved, and analytics are on.
    assertEquals(AnalyticsState.ENABLED, stateWhen(suppressed = false, resolved = true))
    assertEquals(AnalyticsState.ENABLED, stateWhen(suppressed = false, resolved = false))
    // Suppressed after it resolved (or failed to): analytics are off.
    assertEquals(AnalyticsState.SUPPRESSED, stateWhen(suppressed = true, resolved = true))
    // Suppressed only provisionally: it is still resolving.
    assertEquals(AnalyticsState.UNRESOLVED, stateWhen(suppressed = true, resolved = false))
  }

  private fun stateWhen(suppressed: Boolean, resolved: Boolean): AnalyticsState =
    DartSettingsAnalyticsService.analyticsState(suppressed, resolved)

  private fun someEvent(): AnalyticsData =
    ProjectWizardData(AnalyticsConstants.DART_CREATE, "console", AnalyticsConstants.OUTCOME_SUCCESS, project)

  /** Waits for the report jobs, dispatching EDT events (blocking the EDT could deadlock with their read actions). */
  private fun join(vararg jobs: Job?) {
    val active = jobs.filterNotNull()
    PlatformTestUtil.waitWithEventsDispatching("The report jobs didn't finish", { active.all(Job::isCompleted) }, 10)
  }
}
