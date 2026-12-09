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
import com.jetbrains.lang.dart.sdk.DartConfigurable
import com.jetbrains.lang.dart.sdk.DartSdk
import com.jetbrains.lang.dart.sdk.DartSdkLibUtil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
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

  /** Replaces the report of the settings event in [reportIfNeeded] for tests. */
  @TestOnly
  @Volatile
  internal var reportForTests: ((SettingsReportInfo) -> Unit)? = null

  /** Replaces the report of a [reportWhenUsable] event for tests. */
  @TestOnly
  @Volatile
  internal var reportEventForTests: ((AnalyticsData) -> Unit)? = null

  /**
   * Replaces the wait for the analytics configuration, and its result, when either test hook above is set. Called once
   * per attempt.
   */
  @TestOnly
  @Volatile
  internal var configurationForTests: () -> AnalyticsState = { AnalyticsState.ENABLED }

  /** How long a [reportWhenUsable] event waits before checking the analytics configuration again (shorter in tests). */
  @Volatile
  internal var unresolvedRetryDelayMs = UNRESOLVED_RETRY_DELAY_MS
    @TestOnly set

  /** Whether events can be sent, once the analytics configuration has had its (bounded) time to resolve. */
  internal enum class AnalyticsState {
    ENABLED,

    /** The configuration resolved (or failed to), and analytics are off. */
    SUPPRESSED,

    /** The configuration is still resolving: analytics may yet turn out to be enabled. */
    UNRESOLVED,
  }

  /**
   * Reports [data] once the project is open and Dart support is usable in it: right away if that's already so, and
   * otherwise at the next [reportIfNeeded] call that finds it so. For events about a project that can't deliver them
   * yet, such as one the new-project wizard has just created.
   *
   * The event is reported at most once. It's dropped if analytics are off, and never reported if Dart support doesn't
   * become usable while the project is open. If the analytics configuration is still resolving, the event keeps
   * waiting (see [reportIfNeeded]). Safe to call from any thread.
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
   *
   * If the analytics configuration hasn't resolved after the bounded wait, the settings event is dropped (it has one
   * attempt). Waiting events get [UNRESOLVED_RETRIES] more looks at the configuration, [UNRESOLVED_RETRY_DELAY_MS]
   * apart, because no later call may come for them (a project created without a template runs no `pub get`); if it
   * still hasn't resolved, they stay queued for a later call.
   */
  fun reportIfNeeded(): Job? {
    val claimed = claimed
    val pendingEvents = pendingEvents
    if (project.isDisposed || (claimed.get() && pendingEvents.isEmpty())) return null
    val reportForTests = reportForTests
    val reportEventForTests = reportEventForTests
    val configurationForTests = configurationForTests
    val hasTestHook = reportForTests != null || reportEventForTests != null
    // Analytics are always suppressed in tests: don't fetch the config from the many tests that configure an SDK.
    if (!hasTestHook && ApplicationManager.getApplication().isUnitTestMode) return null

    return cs.launch {
      val info = readAction { settingsReportInfo() } ?: return@launch
      val sdk = info.sdk
      if (sdk == null && !hasTestHook) return@launch
      val reportSettings = claimed.compareAndSet(false, true)
      val events = generateSequence { pendingEvents.poll() }.toList()
      if (!reportSettings && events.isEmpty()) return@launch

      suspend fun awaitState(): AnalyticsState {
        if (hasTestHook || sdk == null) return configurationForTests()
        val resolved = runInterruptible(Dispatchers.IO) {
          Analytics.getConfiguration(sdk, project)
          // getConfiguration swallows an interrupt, so check for cancellation before the next wait.
          ensureActive()
          // getConfiguration gives up after 700 ms; wait (bounded) for a slower resolution rather than drop the event.
          Analytics.awaitConfigurationResolved(ANALYTICS_CONFIG_WAIT_MS)
        }
        ensureActive()
        // The global state, not getConfiguration's result: a retry of a failed resolution replaces that object.
        return analyticsState(suppressed = Analytics.suppressAnalytics, resolved = resolved)
      }

      var state = awaitState()
      if (project.isDisposed) return@launch
      if (reportSettings && state == AnalyticsState.ENABLED) {
        if (hasTestHook) reportForTests?.invoke(info) else Analytics.report(buildSettingsData(project, info))
      }

      var retries = 0
      while (state == AnalyticsState.UNRESOLVED && events.isNotEmpty() && retries++ < UNRESOLVED_RETRIES) {
        delay(unresolvedRetryDelayMs)
        state = awaitState()
        if (project.isDisposed) return@launch
      }
      when (state) {
        AnalyticsState.ENABLED ->
          if (hasTestHook) events.forEach { reportEventForTests?.invoke(it) } else events.forEach(Analytics::report)
        AnalyticsState.SUPPRESSED -> Unit
        // Still resolving: keep the events for a later call.
        AnalyticsState.UNRESOLVED -> pendingEvents.addAll(events)
      }
    }
  }

  /**
   * The settings to report, or `null` if Dart support isn't usable: the project isn't open yet (a new project, while
   * the wizard is still setting it up), no SDK, no module with Dart enabled, or an SDK too old to run the DTD, which
   * delivers analytics events (fixing it later can still report).
   */
  private fun settingsReportInfo(): SettingsReportInfo? {
    if (project.isDisposed || !project.isInitialized) return null
    val sdk = DartSdk.getDartSdk(project) ?: return null
    if (!DartToolingDaemonService.isDartSdkVersionSufficient(sdk)) return null
    if (ModuleManager.getInstance(project).modules.none { DartSdkLibUtil.isDartSdkEnabled(it) }) return null
    return SettingsReportInfo(sdk, true, sdk.version, DartConfigurable.isExperimentalLspFeaturesEnabled(project))
  }

  /** Lets a test report again: the light test project, and so this service, is shared between tests. */
  @TestOnly
  internal fun resetForTests() {
    reportForTests = null
    reportEventForTests = null
    configurationForTests = { AnalyticsState.ENABLED }
    unresolvedRetryDelayMs = UNRESOLVED_RETRY_DELAY_MS
    pendingEvents = ConcurrentLinkedQueue()
    claimed = AtomicBoolean()
  }

  companion object {
    /**
     * How long the report waits for the analytics config to resolve. If it takes longer, the settings event is dropped,
     * and [reportWhenUsable] events try again (see [UNRESOLVED_RETRIES]).
     */
    private const val ANALYTICS_CONFIG_WAIT_MS = 3_000L

    /** How many more times, and how far apart, a [reportWhenUsable] event looks at a configuration still resolving. */
    internal const val UNRESOLVED_RETRIES = 3
    private const val UNRESOLVED_RETRY_DELAY_MS = 10_000L

    /**
     * What the analytics configuration allows after a bounded wait for it: [suppressed] is the global flag (the
     * provisional `true` until the configuration resolves), and [resolved] is whether it resolved, or failed to, in
     * time.
     */
    internal fun analyticsState(suppressed: Boolean, resolved: Boolean): AnalyticsState = when {
      !suppressed -> AnalyticsState.ENABLED
      resolved -> AnalyticsState.SUPPRESSED
      else -> AnalyticsState.UNRESOLVED
    }

    @JvmStatic
    fun getInstance(project: Project): DartSettingsAnalyticsService = project.service()
  }
}
