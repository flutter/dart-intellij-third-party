/*
 * Copyright 2026 The Chromium Authors. All rights reserved.
 * Use of this source code is governed by a BSD-style license that can be
 * found in the LICENSE file.
 */

package com.jetbrains.lang.dart

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.readAction
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.project.Project
import com.jetbrains.lang.dart.analytics.Analytics
import com.jetbrains.lang.dart.analytics.AnalyticsData
import com.jetbrains.lang.dart.ide.toolingDaemon.DartToolingDaemonService
import com.jetbrains.lang.dart.lsp.DartFullLspMode
import com.jetbrains.lang.dart.sdk.DartConfigurable
import com.jetbrains.lang.dart.sdk.DartSdk
import com.jetbrains.lang.dart.sdk.DartSdkLibUtil
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import org.jetbrains.annotations.TestOnly
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Reports the settings analytics event ([buildSettingsData]) once per project session, the first time Dart support is
 * usable: on project open ([DartStartupActivity]), or later, when Dart support is enabled or the Dart SDK library
 * appears ([DartWorkspaceModelChangeListener]) or a `pub get` finishes (`DartPubActionBase`). Without the later calls,
 * new and cloned Flutter projects, and projects whose SDK is set after open, would never report it.
 *
 * It also reports, at the same moments, any other event that had to wait for Dart support to be usable: see
 * [reportWhenUsable].
 */
@Service(Service.Level.PROJECT)
class DartSettingsAnalyticsService private constructor(private val project: Project, private val cs: CoroutineScope) {

  /**
   * Set once the settings report is in flight or done (even if analytics turn out to be suppressed): it happens at most
   * once. [resetForTests] swaps in a new one, so a report still in flight from an earlier test can't claim it.
   */
  @Volatile
  private var claimed = AtomicBoolean()

  /**
   * The [reportWhenUsable] events still waiting for Dart support to be usable. [resetForTests] swaps in a new queue,
   * so a report still in flight from an earlier test can't take a later test's event.
   */
  @Volatile
  private var pendingEvents = ConcurrentLinkedQueue<AnalyticsData>()

  /** Replaces the config wait and the report of the settings event in [reportIfNeeded] for tests. */
  @TestOnly
  @Volatile
  internal var reportForTests: ((SettingsReportInfo) -> Unit)? = null

  /** Replaces the config wait and the report of a [reportWhenUsable] event for tests. */
  @TestOnly
  @Volatile
  internal var reportEventForTests: ((AnalyticsData) -> Unit)? = null

  /** Whether analytics count as enabled after the config wait, when either test hook above is set. */
  @TestOnly
  @Volatile
  internal var analyticsEnabledForTests = true

  /**
   * Reports [data] once the project is open and Dart support is usable in it: right away if that's already so, and
   * otherwise at the next [reportIfNeeded] call that finds it so. For events about a project that can't deliver them
   * yet, such as one the new-project wizard has just created.
   *
   * The event is reported at most once, and never if Dart support doesn't become usable while the project is open.
   * Like the settings event, it's dropped if analytics are off or the analytics configuration hasn't resolved after
   * the bounded wait. Keeping it for later wouldn't help then: the project's DTD, which delivers events, waits for
   * the configuration with the same bound and otherwise starts with analytics suppressed for the session (see
   * `DartToolingDaemonService.startServiceIfNeeded`). Safe to call from any thread.
   */
  fun reportWhenUsable(data: AnalyticsData): Job? {
    // As in reportIfNeeded: nothing is reported in tests without a hook, so don't keep the event either.
    if (reportEventForTests == null && ApplicationManager.getApplication().isUnitTestMode) return null
    pendingEvents.add(data)
    return reportIfNeeded()
  }

  /**
   * Reports the settings event if Dart support is usable and it hasn't been reported in this session, and any
   * [reportWhenUsable] events that are waiting. Safe to call repeatedly, from any thread: it returns at once and
   * reports in the background.
   */
  fun reportIfNeeded(): Job? {
    val claimed = claimed
    val pendingEvents = pendingEvents
    if (project.isDisposed || (claimed.get() && pendingEvents.isEmpty())) return null
    val reportForTests = reportForTests
    val reportEventForTests = reportEventForTests
    val analyticsEnabledForTests = analyticsEnabledForTests
    val hasTestHook = reportForTests != null || reportEventForTests != null
    // Analytics are always suppressed in tests: don't fetch the config from the many tests that configure an SDK.
    if (!hasTestHook && ApplicationManager.getApplication().isUnitTestMode) return null

    return cs.launch {
      // A call that sees the settings event claimed can't report it, so it doesn't read the settings.
      val info = readAction { settingsReportInfo(withSettings = !claimed.get()) } ?: return@launch
      val reportSettings = claimed.compareAndSet(false, true)
      val events = generateSequence { pendingEvents.poll() }.toList()
      if (!reportSettings && events.isEmpty()) return@launch

      if (hasTestHook) {
        if (!analyticsEnabledForTests) return@launch
        if (reportSettings) reportForTests?.invoke(info)
        events.forEach { reportEventForTests?.invoke(it) }
        return@launch
      }
      val sdk = info.sdk ?: return@launch
      runInterruptible(Dispatchers.IO) {
        Analytics.getConfiguration(sdk, project)
        // getConfiguration swallows an interrupt, so check for cancellation before the next wait.
        ensureActive()
        // getConfiguration gives up after 700 ms; wait (bounded) for a slower resolution rather than drop the events.
        Analytics.awaitConfigurationResolved(ANALYTICS_CONFIG_WAIT_MS)
      }
      ensureActive()
      // The global state, not getConfiguration's result: a retry of a failed resolution replaces that object.
      if (project.isDisposed || Analytics.suppressAnalytics) return@launch

      if (reportSettings) Analytics.report(buildSettingsData(project, info))
      events.forEach(Analytics::report)
    }
  }

  /**
   * The settings to report, or `null` if Dart support isn't usable: the project isn't open yet (a new project, while
   * the wizard is still setting it up), no SDK, no module with Dart enabled, or an SDK too old to run the DTD, which
   * delivers analytics events (fixing it later can still report).
   */
  private fun settingsReportInfo(withSettings: Boolean): SettingsReportInfo? {
    if (project.isDisposed || !project.isInitialized) return null
    val sdk = DartSdk.getDartSdk(project) ?: return null
    if (!DartToolingDaemonService.isDartSdkVersionSufficient(sdk)) return null
    if (ModuleManager.getInstance(project).modules.none { DartSdkLibUtil.isDartSdkEnabled(it) }) return null
    return SettingsReportInfo(
      sdk,
      true,
      sdk.version,
      DartConfigurable.isExperimentalLspFeaturesSettingEnabled(project),
      DartFullLspMode.isEnabled(),
      if (withSettings) DartSettingsAnalytics.values(project, sdk.homePath) else emptyMap(),
    )
  }

  /** Lets a test report again: the light test project, and so this service, is shared between tests. */
  @TestOnly
  internal fun resetForTests() {
    reportForTests = null
    reportEventForTests = null
    analyticsEnabledForTests = true
    pendingEvents = ConcurrentLinkedQueue()
    claimed = AtomicBoolean()
  }

  companion object {
    /** How long the report waits for the analytics config to resolve; if it takes longer, the events are dropped. */
    private const val ANALYTICS_CONFIG_WAIT_MS = 3_000L

    @JvmStatic
    fun getInstance(project: Project): DartSettingsAnalyticsService = project.service()

    /**
     * Reports a click on a notification's link as an action event with the given [id] and [place], through
     * [reportWhenUsable]: the notifications about a missing Dart SDK or Dart support are usually shown when Dart
     * support isn't usable, and a click on one is what tends to make it so. [id] and [place] must be fixed values
     * (constants), never free text. Never fails the click: a failure to report is swallowed (a cancellation is passed
     * on).
     */
    @JvmStatic
    fun reportClickWhenUsable(project: Project, id: String, place: String) {
      try {
        if (project.isDisposed) return
        getInstance(project).reportWhenUsable(AnalyticsData.forAction(id, place, project))
      }
      catch (e: CancellationException) {
        // (A ProcessCanceledException is one too.)
        throw e
      }
      catch (_: Exception) {
      }
    }
  }
}
