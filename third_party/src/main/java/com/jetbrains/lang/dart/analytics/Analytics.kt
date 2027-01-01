/*
 * Copyright 2025 The Chromium Authors. All rights reserved.
 * Use of this source code is governed by a BSD-style license that can be
 * found in the LICENSE file.
 */

package com.jetbrains.lang.dart.analytics

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.intellij.CommonBundle
import com.intellij.execution.Executor
import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.execution.executors.DefaultDebugExecutor
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.ide.plugins.IdeaPluginDescriptor
import com.intellij.ide.plugins.PluginManagerCore
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.application.ApplicationInfo
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.extensions.PluginId
import com.intellij.openapi.util.Computable
import com.intellij.openapi.util.Disposer
import com.intellij.util.concurrency.AppExecutorUtil
import com.intellij.util.concurrency.annotations.RequiresBackgroundThread
import com.intellij.util.concurrency.annotations.RequiresReadLockAbsence
import com.jetbrains.lang.dart.dtd.DTDProcess
import com.jetbrains.lang.dart.dtd.DTDProcessListener
import com.jetbrains.lang.dart.ide.toolingDaemon.DartToolingDaemonService
import com.jetbrains.lang.dart.logging.PluginLogger
import com.jetbrains.lang.dart.sdk.DartSdk
import com.jetbrains.lang.dart.util.PrintingLogger
import com.jetbrains.lang.dart.websocket.WebSocketException
import org.jetbrains.annotations.TestOnly
import org.jetbrains.annotations.VisibleForTesting
import java.lang.ref.WeakReference
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.function.Consumer
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource


/// Sends logging to the console.
private const val DEBUGGING_LOCALLY = false
private const val DAS_NOTIFICATION_GROUP = "Dart Analysis Server"

private val DEFAULT_RESPONSE_TIMEOUT = 1.seconds

/**
 * DTD can be slow to respond right after it starts (e.g. on IDE startup while
 * indexing), so the startup configuration calls get a longer timeout. They run
 * on a background thread, so this never blocks the UI.
 *
 * This is one overall budget shared by the sequential startup calls
 * (`shouldShowMessage`, then `getConsentMessage` or `telemetryEnabled`), so that
 * the whole read fits within what `DartToolingDaemonService` and
 * `DartSettingsAnalyticsService` wait for (`ANALYTICS_CONFIG_WAIT_MS`).
 * See https://github.com/flutter/dart-intellij-third-party/issues/704.
 */
private val STARTUP_RESPONSE_TIMEOUT = 3.seconds

/** Returns what is left of the shared startup budget, or throws once it is spent. */
private fun remainingStartupBudget(deadline: TimeSource.Monotonic.ValueTimeMark): Duration {
  val remaining = -deadline.elapsedNow()
  if (!remaining.isPositive()) {
    throw TimeoutException("Unified analytics startup configuration exceeded $STARTUP_RESPONSE_TIMEOUT.")
  }
  return remaining
}

private object UnifiedAnalytics {
  object Property {
    const val EVENT = "event"
    const val EVENT_DATA = "eventData"
    const val EVENT_NAME = "eventName"
    const val RESULT = "result"
    const val TOOL = "tool"
    const val VALUE = "value"
  }

  /** Environment variables used by the unified analytics package. */
  object Env {
    // For more context on these environment variables, see https://github.com/Dart-Code/Dart-Code/issues/5561.
    // Environment variable used to specify the IDE name, e.g. IntelliJ IDEA.
    const val IDE_NAME = "DASH__IDE_NAME"
    // Environment variable used to specify the IDE platform version.
    const val IDE_VERSION = "DASH__IDE_VERSION"
    // Environment variable used to specify the plugin name, e.g. Dart.
    const val PLUGIN_NAME = "DASH__PLUGIN_NAME"
    // Environment variable used to specify the plugin version.
    const val PLUGIN_VERSION = "DASH__PLUGIN_VERSION"
    // Environment variable used to suppress analytics.
    const val SUPPRESS_ANALYTICS = "DASH__SUPPRESS_ANALYTICS"
    // Environment variable used to specify the top-level tool.
    const val TOOL = "DASH__TOOL"
  }

  private val logger: Logger =
    if (DEBUGGING_LOCALLY) PrintingLogger.SYSTEM_OUT else PluginLogger.createLogger(UnifiedAnalytics::class.java)

  /// Service name for the DTD-hosted unified analytics service.
  const val SERVICE_NAME = "UnifiedAnalytics"

  /// Service method name for the method that determines whether the unified
  /// analytics client should display the consent message.
  const val SHOULD_SHOW_MESSAGE = "shouldShowMessage"

  /// Service method name for the method that returns the unified analytics
  /// consent message to prompt users with.
  const val GET_CONSENT_MESSAGE = "getConsentMessage"

  /// Service method name for the method that confirms that a unified analytics
  /// client showed the required consent message.
  const val CLIENT_SHOWED_MESSAGE = "clientShowedMessage"

  /// Service method name for the method that sends an event to unified
  /// analytics.
  const val SEND = "send"

  /// Service method name for the method that returns whether unified analytics
  /// telemetry is enabled.
  const val TELEMETRY_ENABLED = "telemetryEnabled"

  fun callServiceWithJsonResponse(
    dtdProcess: DTDProcess,
    name: String,
    timeout: Duration = DEFAULT_RESPONSE_TIMEOUT
  ): JsonElement? {
    val params = JsonObject()
    params.addProperty(Property.TOOL, getToolName())
    var value: JsonElement? = null
    val latch = CountDownLatch(1)
    val requestId = dtdProcess.sendRequest(
      "$SERVICE_NAME.$name",
      params,
      true
    ) { response ->
      logger.debug("$SERVICE_NAME.$name.received: ")
      val result = response[Property.RESULT]
      if (result is JsonObject) {
        value = result[Property.VALUE]
      }
      logger.debug("\t$response")
      latch.countDown()
    }

    val completed = latch.await(timeout.inWholeMilliseconds, TimeUnit.MILLISECONDS)
    if (!completed) {
      // Drop the pending consumer so it isn't retained for a response that may never come.
      dtdProcess.cancelRequest(requestId)
      throw TimeoutException("Call to $SERVICE_NAME.$name timed out after $timeout.")
    }

    return value
  }

  fun callServiceWithNoResponse(dtdProcess: DTDProcess, name: String, timeout: Duration = DEFAULT_RESPONSE_TIMEOUT) {
    callServiceWithJsonResponse(dtdProcess, name, timeout)
  }

  fun callServiceWithStringResponse(
    dtdProcess: DTDProcess,
    name: String,
    timeout: Duration = DEFAULT_RESPONSE_TIMEOUT
  ): String? =
    callServiceWithJsonResponse(dtdProcess, name, timeout)?.asString

  fun callServiceWithBoolResponse(
    dtdProcess: DTDProcess,
    name: String,
    timeout: Duration = DEFAULT_RESPONSE_TIMEOUT
  ): Boolean =
    callServiceWithJsonResponse(dtdProcess, name, timeout)?.asBoolean ?: false
}

class AnalyticsConfiguration {
  var shouldShowMessage: Boolean = false
    internal set
  var consentMessage: String? = null
    internal set
  var telemetryEnabled: Boolean = false
    internal set

  val suppressAnalytics: Boolean
    get() = shouldShowMessage || !telemetryEnabled
}

/**
 * Decides when to retry resolving the analytics configuration after a failed attempt, so a failure isn't cached for
 * the rest of the IDE session: retry after each backoff in turn, then give up.
 */
@VisibleForTesting
internal class ConfigRetryPolicy(private val backoffMs: LongArray = longArrayOf(60_000, 300_000)) {
  private var failures = 0
  private var failed = false
  private var nextRetryAtMs = 0L

  /** Records a failed attempt; returns the delay before the next retry, or `null` if there are no retries left. */
  @Synchronized
  fun onFailure(nowMs: Long): Long? {
    failed = true
    val delay = backoffMs.getOrNull(failures)
    failures++
    nextRetryAtMs = if (delay != null) nowMs + delay else Long.MAX_VALUE
    return delay
  }

  @Synchronized
  fun onSuccess() {
    failed = false
    failures = 0
  }

  /** Claims the retry if one is due (the last attempt failed and its backoff has elapsed). */
  @Synchronized
  fun tryClaimRetry(nowMs: Long): Boolean {
    if (!failed || nowMs < nextRetryAtMs) return false
    failed = false
    return true
  }
}

private object AnalyticsConfigurationManager {
  private const val INITIALIZATION_TIMEOUT_IN_MS: Long = 700

  @Volatile
  lateinit var data: AnalyticsConfiguration

  @Volatile
  private var initLatch = CountDownLatch(1)
  private val retryPolicy = ConfigRetryPolicy()
  
  val safeData: AnalyticsConfiguration?
    get() = if (::data.isInitialized) data else null

  @Volatile
  private var isInitializing = false

  /** A monotonic clock for retry backoffs (immune to wall-clock changes). */
  private fun nowMs(): Long = TimeUnit.NANOSECONDS.toMillis(System.nanoTime())

  fun getConfiguration(sdk: DartSdk, project: Project, logger: Logger): AnalyticsConfiguration {
    logger.debug("Analytics.getConfiguration")

    var shouldInitialize = false
    val currentData: AnalyticsConfiguration
    val currentLatch: CountDownLatch
    synchronized(this) {
      if (!isInitializing) {
        isInitializing = true
        shouldInitialize = true
      }
      else if (initLatch.count == 0L && retryPolicy.tryClaimRetry(nowMs())) {
        // The last attempt failed and its backoff has elapsed: try again.
        initLatch = CountDownLatch(1)
        shouldInitialize = true
      }
      if (shouldInitialize) {
        data = AnalyticsConfiguration()
      }
      currentData = data
      currentLatch = initLatch
    }

    if (!shouldInitialize && currentLatch.count == 0L) return currentData

    // TODO (pq): capture timing info and report (if analytics are enabled)
    if (shouldInitialize) {
      // Return a default configuration (that suppresses analytics) when running tests.
      if (ApplicationManager.getApplication().isUnitTestMode) {
        currentLatch.countDown()
        return currentData
      }

      // Settles this attempt once: records the outcome for retries, then releases waiters.
      val settled = AtomicBoolean()
      fun settle(success: Boolean) {
        if (!settled.compareAndSet(false, true)) return
        if (success) {
          retryPolicy.onSuccess()
        }
        else {
          val delay = retryPolicy.onFailure(nowMs())
          // SDKs older than the minimum have no analytics service to retry against. A later natural call (e.g. after
          // an SDK update) can still claim the retry.
          if (delay != null && DartToolingDaemonService.isDartSdkVersionSufficient(sdk)) {
            logger.info("Analytics configuration failed; retrying in $delay ms")
            scheduleRetry(WeakReference(project), logger, delay)
          }
        }
        currentLatch.countDown()
      }

      // Older SDKs don't ship `dart tooling-daemon`; starting it would fail and every
      // analytics call would time out. Keep the default (suppressed) configuration.
      // See https://github.com/flutter/dart-intellij-third-party/issues/704.
      if (!DartToolingDaemonService.isDartSdkVersionSufficient(sdk)) {
        logger.debug("Dart SDK ${sdk.version} does not support DTD; analytics are suppressed.")
        settle(false)
        return currentData
      }

      val dtdProcess = DTDProcess()
      dtdProcess.listener = object : DTDProcessListener {
        override fun onProcessStarted(uri: String?) {
          logger.debug("DartAnalysisServerService.onProcessStarted")

          val params = JsonObject()
          params.addProperty(UnifiedAnalytics.Property.TOOL, getToolName())

          var success = false
          try {
            val deadline = TimeSource.Monotonic.markNow() + STARTUP_RESPONSE_TIMEOUT
            currentData.shouldShowMessage =
              UnifiedAnalytics.callServiceWithBoolResponse(
                dtdProcess, UnifiedAnalytics.SHOULD_SHOW_MESSAGE, remainingStartupBudget(deadline)
              )
            if (currentData.shouldShowMessage) {
              currentData.consentMessage =
                UnifiedAnalytics.callServiceWithStringResponse(
                  dtdProcess, UnifiedAnalytics.GET_CONSENT_MESSAGE, remainingStartupBudget(deadline)
                )
              currentData.telemetryEnabled = false // No need to ask
            } else {
              currentData.telemetryEnabled =
                UnifiedAnalytics.callServiceWithBoolResponse(
                  dtdProcess, UnifiedAnalytics.TELEMETRY_ENABLED, remainingStartupBudget(deadline)
                )
            }

            // Update global suppression state (note that the default is to suppress).
            Analytics.suppressAnalytics = currentData.suppressAnalytics

            success = true
            settle(true)
            val consentMessage = currentData.consentMessage
            if (currentData.shouldShowMessage && !consentMessage.isNullOrBlank()) {
              // Process termination happens after the prompt.
              scheduleConsentPromptNotification(project, consentMessage, dtdProcess, logger)
            } else {
              dtdProcess.terminate()
            }
          } catch (t: Throwable) {
            // Fail gracefully: analytics stay suppressed (the default) and no IDE error is reported.
            logger.warn("Failed to read unified analytics configuration; analytics are suppressed.", t)
            dtdProcess.terminate()
          } finally {
            settle(success)
          }
        }

        // If the DTD exits before it starts (e.g. it crashes without printing anything), onProcessStarted never runs.
        // Settle as a failure so waiters don't block and a retry is scheduled. A no-op once settled.
        override fun onProcessTerminated() {
          settle(false)
        }
      }
      ApplicationManager.getApplication().executeOnPooledThread {
        try {
          dtdProcess.start(sdk)
        } catch (t: Throwable) {
          logger.warn("Failed to start DTD process", t)
          settle(false)
        }
      }
    }

    try {
      currentLatch.await(INITIALIZATION_TIMEOUT_IN_MS, TimeUnit.MILLISECONDS)
    } catch (_: InterruptedException) {
      logger.debug("[DTDProcess] analytics data initialization timed out.")
    }

    return currentData
  }

  /**
   * Retries [getConfiguration] after [delayMs], against the original project if it's still open (otherwise any open
   * project) and its current SDK. Holds the project weakly so a pending retry doesn't leak a closed project.
   */
  private fun scheduleRetry(projectRef: WeakReference<Project>, logger: Logger, delayMs: Long) {
    AppExecutorUtil.getAppScheduledExecutorService().schedule(Runnable {
      val application = ApplicationManager.getApplication()
      if (application == null || application.isDisposed) return@Runnable
      application.executeOnPooledThread {
        val target = projectRef.get()?.takeUnless { it.isDisposed }
                     ?: ProjectManager.getInstance().openProjects.firstOrNull { !it.isDisposed }
                     ?: return@executeOnPooledThread
        val currentSdk = application.runReadAction(Computable<DartSdk?> {
          if (target.isDisposed) null else DartSdk.getDartSdk(target)
        }) ?: return@executeOnPooledThread
        getConfiguration(currentSdk, target, logger)
      }
    }, delayMs, TimeUnit.MILLISECONDS)
  }

  /** See [Analytics.awaitConfigurationResolved]. */
  fun awaitResolved(timeoutMs: Long): Boolean = isInitializing && initLatch.await(timeoutMs, TimeUnit.MILLISECONDS)

  private fun scheduleConsentPromptNotification(
    project: Project,
    consentMessage: String,
    dtdProcess: DTDProcess,
    logger: Logger
  ) {
    ApplicationManager.getApplication().invokeLater {
      NotificationGroupManager.getInstance()
        .getNotificationGroup(DAS_NOTIFICATION_GROUP)
        .createNotification(consentMessage, NotificationType.INFORMATION).also { notification ->
          notification.addAction(object : AnAction(CommonBundle.getOkButtonText()) {
            override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

            override fun actionPerformed(e: AnActionEvent) {
              try {
                notification.expire()
              } finally {
                // actionPerformed runs on the EDT; do the blocking DTD call in the background.
                ApplicationManager.getApplication().executeOnPooledThread {
                  try {
                    UnifiedAnalytics.callServiceWithNoResponse(dtdProcess, UnifiedAnalytics.CLIENT_SHOWED_MESSAGE)
                  } catch (t: Throwable) {
                    logger.warn("Failed to confirm the analytics consent message was shown.", t)
                  } finally {
                    dtdProcess.terminate()
                  }
                }
              }
            }
          })
          notification.notify(project)
        }
    }
  }
}

object Analytics {

  private val logger: Logger =
    if (DEBUGGING_LOCALLY) PrintingLogger.SYSTEM_OUT else PluginLogger.createLogger(Analytics::class.java)

  private val reporter: AnalyticsReporter
    get() = if (DEBUGGING_LOCALLY) PrintingReporter else AnalyticsReporter.forConfiguration(
      AnalyticsConfigurationManager.safeData
    )

  @Volatile
  var suppressAnalytics: Boolean = true
    internal set

  // The attribution members below are public API for the Flutter plugin, which supports IDEs and
  // Dart plugin versions that predate them. Flutter callers must catch LinkageError (or gate on
  // the Dart plugin version) until their minimum Dart plugin version is 512.0.0.

  /**
   * The Dart unified analytics tool label for the running IDE: `android-studio-plugins` in
   * Android Studio and `intellij-plugins` everywhere else.
   *
   * Java: `Analytics.getTool()`. Available since Dart plugin 512.0.0.
   */
  @JvmStatic
  val tool: String
    get() = getToolName()

  /**
   * The raw product code of the running IDE (for example `IC`, `IU`, `AI`, `WS`, `PS`, `GO`).
   *
   * Report this as its own field. Never use it as the [tool] label: Dart's `DashTool.fromLabel`
   * throws on unknown labels.
   *
   * Java: `Analytics.getProductCode()`. Available since Dart plugin 512.0.0.
   */
  @JvmStatic
  val productCode: String
    get() = ApplicationInfo.getInstance().build.productCode

  /**
   * The version of the plugin with the given [id] (for example
   * [AnalyticsConstants.DART_PLUGIN_ID] or [AnalyticsConstants.FLUTTER_PLUGIN_ID]), or `null` if
   * it isn't installed or is disabled.
   *
   * Safe to call from any thread. The result isn't cached and each call scans the loaded plugins,
   * so callers on hot paths (per event, per URL) should cache it.
   *
   * Java: `Analytics.pluginVersion(id)`. Available since Dart plugin 512.0.0.
   */
  @JvmStatic
  fun pluginVersion(id: String): String? = findLoadedPlugin(id)?.version

  @JvmStatic
  fun getConfiguration(sdk: DartSdk, project: Project): AnalyticsConfiguration =
    AnalyticsConfigurationManager.getConfiguration(sdk, project, logger)

  /**
   * Blocks up to [timeoutMs] until the configuration requested by [getConfiguration] resolves or fails, and returns
   * whether it did (`false` at once if it was never requested). Until then [suppressAnalytics] is the provisional
   * `true`, which a process launched with [updateEnvironment] keeps for its lifetime. Throws [InterruptedException]
   * if interrupted.
   */
  @RequiresBackgroundThread
  @RequiresReadLockAbsence
  internal fun awaitConfigurationResolved(timeoutMs: Long): Boolean {
    val resolved = AnalyticsConfigurationManager.awaitResolved(timeoutMs)
    if (!resolved) {
      logger.info("Analytics configuration not resolved after $timeoutMs ms; continuing with analytics suppressed")
    }
    return resolved
  }

  private val testObserver = ThreadLocal<Consumer<AnalyticsData>>()

  /** Observes attempted reports on this thread without changing consent or delivery. */
  @TestOnly
  @JvmStatic
  fun withReportObserver(observer: Consumer<AnalyticsData>, action: Runnable) {
    check(ApplicationManager.getApplication().isUnitTestMode)
    val previous = testObserver.get()
    testObserver.set(observer)
    try {
      action.run()
    } finally {
      if (previous == null) testObserver.remove() else testObserver.set(previous)
    }
  }

  /**
   * Test-only env vars merged last into every environment built by [updateEnvironment]
   * (the analysis server, DTD, pub, run configurations, ...).
   */
  @Volatile
  private var testEnvironmentOverrides: Map<String, String>? = null

  /**
   * Adds or overrides environment variables for every process configured via
   * [updateEnvironment] until [parentDisposable] is disposed.
   *
   * Overrides are applied *after* the regular `DASH__*` values, so they can replace them.
   * A later call replaces (does not merge with) earlier overrides; disposing it restores
   * whatever was installed before.
   *
   * This is global rather than thread-local (unlike [withReportObserver]) because
   * sub-tools such as the analysis server are spawned from whichever thread first
   * needs them, which is often not the test thread.
   */
  @TestOnly
  @JvmStatic
  fun setEnvironmentOverridesForTests(overrides: Map<String, String>, parentDisposable: Disposable) {
    check(ApplicationManager.getApplication().isUnitTestMode)
    val previous = testEnvironmentOverrides
    val installed = overrides.toMap()
    testEnvironmentOverrides = installed
    Disposer.register(parentDisposable) {
      // Only restore if nobody replaced these overrides in the meantime; otherwise disposing a stale
      // scope would silently drop a newer caller's overrides (e.g. its isolated HOME).
      if (testEnvironmentOverrides === installed) testEnvironmentOverrides = previous
    }
  }

  @JvmStatic
  fun report(data: AnalyticsData) {
    testObserver.get()?.accept(data)
    data.reportTo(reporter)
  }

  /**
   * Why an event, or one of its fields, was dropped, as passed to [setDropObserverForTests].
   *
   * Available since Dart plugin 512.0.0.
   */
  object DropReason {
    /** The event has no id. */
    const val NO_ID = "no_id"

    /** The event has no project, or the default project. */
    const val NO_PROJECT = "no_project"

    /** The event's project was disposed before it was sent. */
    const val PROJECT_DISPOSED = "project_disposed"

    /** A field's value isn't a `String`, `Boolean` or `Int`. Only that field is dropped. */
    const val UNSUPPORTED_VALUE = "unsupported_value"

    /** The DTD socket closed mid-send. */
    const val SEND_FAILED = "send_failed"

    /** DTD answered `UnifiedAnalytics.send` with an error. */
    const val DTD_ERROR = "dtd_error"
  }

  @Volatile
  private var dropObserver: Consumer<String>? = null

  /**
   * Records that an event (or, for [DropReason.UNSUPPORTED_VALUE], a field) was dropped, and logs it at debug.
   * [detail] goes to the log only (e.g. a field name or an error code); never pass user data.
   */
  internal fun recordDrop(reason: String, detail: String? = null) {
    dropObserver?.accept(reason)
    logger.debug("Analytics drop: $reason${detail?.let { " ($it)" } ?: ""}")
  }

  /**
   * Observes every recorded drop reason (a [DropReason] value), on any thread, until [parentDisposable] is disposed.
   * Global, unlike [withReportObserver], because drops also happen on the pooled thread that sends events.
   *
   * Available since Dart plugin 512.0.0.
   */
  @TestOnly
  @JvmStatic
  fun setDropObserverForTests(observer: Consumer<String>, parentDisposable: Disposable) {
    check(ApplicationManager.getApplication().isUnitTestMode)
    val previous = dropObserver
    dropObserver = observer
    Disposer.register(parentDisposable) {
      if (dropObserver === observer) dropObserver = previous
    }
  }

  @JvmStatic
  fun recordRunOrDebugSession(mechanism: String, executor: Executor, project: Project?) {
    report(SessionData(sessionTypeFor(executor), mechanism, project))
  }

  /**
   * Reports a test session ([AnalyticsConstants.MECHANISM_TESTS]) with which tests it runs: [testScope] is one of the
   * `AnalyticsConstants.TEST_SCOPE_*` values. Never a test's name or a path.
   */
  @JvmStatic
  fun recordTestSession(testScope: String, executor: Executor, project: Project?) {
    val data = SessionData(sessionTypeFor(executor), AnalyticsConstants.MECHANISM_TESTS, project)
    data.add(AnalyticsConstants.TEST_SCOPE, testScope)
    report(data)
  }

  /**
   * Reports that a `webdev serve` process is about to be started for the IDE's built-in web server
   * ([AnalyticsConstants.MECHANISM_WEB_SERVE]). A request to the built-in server starts it, not an executor, so it is
   * always a run session. Never the served directory or the port.
   */
  @JvmStatic
  fun recordWebServeSession(project: Project?) {
    report(SessionData(AnalyticsConstants.RUN_SESSION_TYPE, AnalyticsConstants.MECHANISM_WEB_SERVE, project))
  }

  private fun sessionTypeFor(executor: Executor): String =
    if (executor.id == DefaultDebugExecutor.EXECUTOR_ID) {
      AnalyticsConstants.DEBUG_SESSION_TYPE
    } else {
      AnalyticsConstants.RUN_SESSION_TYPE
    }

  @JvmStatic
  fun updateEnvironment(commandLine: GeneralCommandLine) {
    updateEnvironment(commandLine.environment)
  }

  @JvmStatic
  fun updateEnvironment(environment:  MutableMap<String, String>) {
      environment[UnifiedAnalytics.Env.TOOL] = getToolName()
      environment[UnifiedAnalytics.Env.SUPPRESS_ANALYTICS] = suppressAnalytics.toString()
      environment[UnifiedAnalytics.Env.IDE_NAME] = ApplicationInfo.getInstance().versionName
      environment[UnifiedAnalytics.Env.IDE_VERSION] = ApplicationInfo.getInstance().fullVersion

      val plugin = findLoadedPlugin(AnalyticsConstants.DART_PLUGIN_ID)
      if (plugin != null) {
          environment[UnifiedAnalytics.Env.PLUGIN_NAME] = plugin.name
          environment[UnifiedAnalytics.Env.PLUGIN_VERSION] = plugin.version
      }

      testEnvironmentOverrides?.let { environment.putAll(it) }
  }
}


class ActionData(id: String?, place: String, project: Project?) :
  AnalyticsData(AnalyticsConstants.ACTION_TYPE, id, project) {

  init {
    add(AnalyticsConstants.PLACE, place)
  }
}

class AssistData(id: String?, project: Project?) :
  AnalyticsData(AnalyticsConstants.ASSIST_TYPE, id, project)

class FixData(id: String?, project: Project?) :
  AnalyticsData(AnalyticsConstants.FIX_TYPE, id, project)

class LegacyRefactoringData(kind: String?, project: Project?) :
  AnalyticsData(AnalyticsConstants.LEGACY_REFACTORING_TYPE, kind, project)

class SettingsData(project: Project?) :
  AnalyticsData(AnalyticsConstants.SETTINGS_TYPE, "settings", project)

/**
 * Reports a user-initiated change to a setting, identified by [setting].
 *
 * Unlike [SettingsData], which reports the state of settings once per project session, this
 * reports a single transition (for example, toggling experimental LSP features).
 */
class SettingsChangeData(setting: String, project: Project?) :
  AnalyticsData(AnalyticsConstants.SETTINGS_CHANGE_TYPE, setting, project)

class SessionData(type: String, mechanism: String, project: Project?) :
  AnalyticsData(type, mechanism, project)

/**
 * Reports a project or module created by a new-project wizard (`type=project_wizard`): which wizard ([id], for example
 * [AnalyticsConstants.DART_CREATE]), the [template] (a fixed value such as an `AnalyticsConstants.TEMPLATE_*` one,
 * never free text) and the [outcome] ([AnalyticsConstants.OUTCOME_SUCCESS] or [AnalyticsConstants.OUTCOME_ERROR]).
 * It also carries the IDE's product code (as the settings event does), which tells IntelliJ IDEA from WebStorm and the
 * other IDEs that share a tool label. Never the project's name or location.
 */
class ProjectWizardData(id: String, template: String, outcome: String, project: Project?) :
  AnalyticsData(AnalyticsConstants.PROJECT_WIZARD_TYPE, id, project) {

  init {
    add(AnalyticsConstants.TEMPLATE, template)
    add(AnalyticsConstants.OUTCOME, outcome)
    add(AnalyticsConstants.PRODUCT_CODE, Analytics.productCode)
  }
}

abstract class AnalyticsData(type: String, val id: String?, val project: Project? = null) {
  val data = mutableMapOf<String, Any>()

  init {
    id?.let { add(AnalyticsConstants.ID, it) }
    add(AnalyticsConstants.TYPE, type)
  }

  fun <T> add(key: DataValue<T>, value: T) = key.addTo(this, value)

  internal operator fun set(key: String, value: Boolean) {
    data[key] = value
  }

  internal operator fun set(key: String, value: Int) {
    data[key] = value
  }

  internal operator fun set(key: String, value: String) {
    data[key] = value
  }

  open fun reportTo(reporter: AnalyticsReporter) {
    // We only report if we have an id for the event.
    if (id == null) {
      Analytics.recordDrop(Analytics.DropReason.NO_ID)
      return
    }
    reporter.process(this)
  }

  companion object {
    @JvmStatic
    fun forAssist(id: String?, project: Project?): AssistData = AssistData(id, project)

    @JvmStatic
    fun forFix(id: String?, project: Project?): FixData = FixData(id, project)

    @JvmStatic
    fun forLegacyRefactoring(kind: String?, project: Project?): LegacyRefactoringData =
      LegacyRefactoringData(kind, project)

    @JvmStatic
    fun forAction(action: AnAction, event: AnActionEvent): ActionData = forAction(
      event.actionManager.getId(action), event.place, event.project
    )

    @JvmStatic
    fun forAction(id: String?, event: AnActionEvent): ActionData = forAction(
      id, event.place, event.project
    )

    @JvmStatic
    fun forAction(id: String?, place: String, project: Project?): ActionData = ActionData(
      id, place, project
    )

    @JvmStatic
    fun forAction(id: String?, project: Project?): ActionData = forAction(
      id, ActionPlaces.UNKNOWN, project
    )
  }
}

object AnalyticsConstants {
  /**
   * The unique identifier for an action or event.
   */
  @JvmField
  val ID = StringValue("id")

  /**
   * The UI location where an action was invoked, as provided by
   * [com.intellij.ui.PlaceProvider.getPlace] (for example, "MainMenu",
   * "MainToolbar", "EditorPopup", "GoToAction", etc.).
   */
  @JvmField
  val PLACE = StringValue("place")

  /**
   * The type of the analytics event (e.g., "action", "assist", "fix", ...).
   */
  @JvmField
  val TYPE = StringValue("type")

  @JvmField
  val DURATION_MS = IntValue("duration_ms")

  @JvmField
  val OUTCOME = StringValue("outcome")

  /** [OUTCOME] values of a [ProjectWizardData] event. */
  const val OUTCOME_SUCCESS = "success"
  const val OUTCOME_ERROR = "error"

  /**
   * The template a [ProjectWizardData] event's project was created from: for the Dart wizard, a `dart create`
   * template id that the plugin knows, `builtin_cmdline` for the plugin's built-in fallback template, or one of the
   * `TEMPLATE_*` values below.
   */
  @JvmField
  val TEMPLATE = StringValue("template")

  /** No template: the wizard's "create sample content" option was off. */
  const val TEMPLATE_NONE = "none"

  /** A template the plugin doesn't know (a newer SDK's, say): its id isn't reported. */
  const val TEMPLATE_OTHER = "other"

  /** The id of the Dart wizard's [ProjectWizardData] event. */
  const val DART_CREATE = "dart_create"

  /**
   * The ids of clicks on the links of the notifications about the Dart SDK and Dart support, reported as action events
   * whose place names the notification. These links aren't registered actions.
   */
  const val DOWNLOAD_DART_SDK_ID = "Dart.sdk.download"
  const val OPEN_DART_SETTINGS_ID = "Dart.settings.open"
  const val ENABLE_DART_SUPPORT_ID = "Dart.support.enable"

  /**
   * The ids of clicks on a notification's own links that turn it away: for this session ("Don't show for this
   * session"), or for good ("Never show again"). Closing a notification any other way isn't reported.
   */
  const val NOTIFICATION_DISMISS_ID = "Dart.notification.dismiss"
  const val NOTIFICATION_DISABLE_ID = "Dart.notification.disable"

  @JvmField
  val EXTRACT_ALL = BooleanValue("extract_all")

  @JvmField
  val CREATE_GETTER = BooleanValue("create_getter")

  @JvmField
  val INLINE_ALL = BooleanValue("inline_all")

  @JvmField
  val CUSTOM_NAME = BooleanValue("custom_name")

  /**
   * The new value of a boolean setting reported by [SettingsChangeData], or of a toggle reported as an action event.
   */
  @JvmField
  val ENABLED = BooleanValue("enabled")

  /**
   * The Dart SDK version (same key as the once-per-project-session [SettingsData] event).
   */
  @JvmField
  val SDK_VERSION = StringValue("sdkVersion")

  /**
   * The version of the Dart plugin (reported once per project session by [SettingsData]).
   *
   * Dev builds report `<version>-dev.<date>-<commit>`, so bucket by prefix in dashboards.
   */
  @JvmField
  val DART_PLUGIN_VERSION = StringValue("dartPluginVersion")

  /**
   * The version of the Flutter plugin, when it is enabled (reported once per project session by
   * [SettingsData]). Dev builds carry a similar suffix to [DART_PLUGIN_VERSION].
   */
  @JvmField
  val FLUTTER_PLUGIN_VERSION = StringValue("flutterPluginVersion")

  /**
   * The raw product code of the running IDE (see [Analytics.productCode]).
   */
  @JvmField
  val PRODUCT_CODE = StringValue("productCode")

  /**
   * The Dart plugin's id, for [Analytics.pluginVersion]. Available since Dart plugin 512.0.0.
   */
  const val DART_PLUGIN_ID = "Dart"

  /**
   * The Flutter plugin's id, for [Analytics.pluginVersion]. Available since Dart plugin 512.0.0.
   */
  const val FLUTTER_PLUGIN_ID = "io.flutter"

  internal const val ACTION_TYPE = "action"
  internal const val ASSIST_TYPE = "assist"
  internal const val FIX_TYPE = "fix"
  internal const val LEGACY_REFACTORING_TYPE = "legacy_refactoring"
  internal const val SETTINGS_TYPE = "settings"
  internal const val SETTINGS_CHANGE_TYPE = "settings_change"
  internal const val DEBUG_SESSION_TYPE = "debug_session"
  internal const val RUN_SESSION_TYPE = "run_session"
  internal const val PROJECT_WIZARD_TYPE = "project_wizard"

  const val MECHANISM_APP = "app"
  const val MECHANISM_TESTS = "tests"
  const val MECHANISM_REMOTE = "remote"
  const val MECHANISM_WEB = "web"

  /** A rerun of a test run's failed tests ("Rerun Failed Tests"), which doesn't go through the test configuration. */
  const val MECHANISM_TESTS_RERUN = "tests_rerun"

  /**
   * A `webdev serve` process that the plugin starts to serve a Dart web app through the IDE's built-in web server.
   * [MECHANISM_WEB] is the Dart Web run configuration, which is another way to serve one.
   */
  const val MECHANISM_WEB_SERVE = "web_serve"

  /**
   * Which tests a test session ([MECHANISM_TESTS]) runs: one of the `TEST_SCOPE_*` values. The key and the values are
   * the Flutter plugin's, so that the two plugins' test sessions read alike.
   */
  @JvmField
  val TEST_SCOPE = StringValue("testScope")

  /** The tests of one file, filtered by name: a group or a single test. */
  const val TEST_SCOPE_NAME = "name"

  /** All the tests of a file. */
  const val TEST_SCOPE_FILE = "file"

  /** All the tests of a directory, which may be a whole package. */
  const val TEST_SCOPE_DIRECTORY = "directory"

  // The plugin's own settings, as fields of the settings event ([SettingsData]): see `DartSettingsAnalytics`. The two
  // that the Dart settings page owns are also the value of their [SettingsChangeData] event. Fixed values only.

  /**
   * "Check for SDK updates": one of the `SDK_UPDATE_CHECK_*` values. Left out when the Dart SDK is part of a Flutter
   * SDK, where the check doesn't apply.
   */
  @JvmField
  val SDK_UPDATE_CHECK = StringValue("sdkUpdateCheck")

  const val SDK_UPDATE_CHECK_OFF = "off"
  const val SDK_UPDATE_CHECK_STABLE = "stable"
  const val SDK_UPDATE_CHECK_STABLE_AND_DEV = "stable_and_dev"

  /** Whether the webdev port isn't the default one. Never the port. */
  @JvmField
  val CUSTOM_WEBDEV_PORT = BooleanValue("customWebdevPort")

  /** "Insert default argument values" (code completion). */
  @JvmField
  val INSERT_DEFAULT_ARG_VALUES = BooleanValue("insertDefaultArgValues")

  /** Code folding: collapse parts by default. */
  @JvmField
  val COLLAPSE_PARTS = BooleanValue("collapseParts")

  /** Code folding: collapse generic parameters by default. */
  @JvmField
  val COLLAPSE_GENERIC_PARAMETERS = BooleanValue("collapseGenericParameters")

  /** Inlay hints: closing labels. */
  @JvmField
  val CLOSING_LABEL_HINTS = BooleanValue("closingLabelHints")

  /** Inlay hints: parameter names, as one of the `PARAMETER_NAME_HINTS_*` values. */
  @JvmField
  val PARAMETER_NAME_HINTS = StringValue("parameterNameHints")

  const val PARAMETER_NAME_HINTS_NONE = "none"
  const val PARAMETER_NAME_HINTS_LITERAL = "literal"
  const val PARAMETER_NAME_HINTS_ALL = "all"

  /** Inlay hints: types (the parent checkbox, not its options). */
  @JvmField
  val TYPE_HINTS = BooleanValue("typeHints")

  /** The Dart code style's line length, as a bucket: `80`, `100`, `120` or [LINE_LENGTH_OTHER]. No other number. */
  @JvmField
  val LINE_LENGTH = StringValue("lineLength")

  const val LINE_LENGTH_OTHER = "other"
}

sealed class DataValue<T>(val name: String) {
  abstract fun addTo(data: AnalyticsData, value: T)
}

class StringValue(name: String) : DataValue<String>(name) {
  override fun addTo(data: AnalyticsData, value: String) {
    data[name] = value
  }
}

class IntValue(name: String) : DataValue<Int>(name) {
  override fun addTo(data: AnalyticsData, value: Int) {
    data[name] = value
  }
}

class BooleanValue(name: String) : DataValue<Boolean>(name) {
  override fun addTo(data: AnalyticsData, value: Boolean) {
    data[name] = value
  }
}

abstract class AnalyticsReporter {
  internal abstract fun process(data: AnalyticsData)

  companion object {
    fun forConfiguration(config: AnalyticsConfiguration?): AnalyticsReporter = config?.let { c ->
      if (c.suppressAnalytics || !c.telemetryEnabled) {
        NoOpReporter
      } else {
        UnifiedAnalyticsReporter
      }
    } ?: NoOpReporter
  }
}

internal object PrintingReporter : AnalyticsReporter() {
  override fun process(data: AnalyticsData) = println(data.data)
}

internal object NoOpReporter : AnalyticsReporter() {
  override fun process(data: AnalyticsData) = Unit
}

internal object UnifiedAnalyticsReporter : AnalyticsReporter() {
  const val IDE_EVENT = "ide_event"

  override fun process(data: AnalyticsData) {
    // Skip disposed and default projects: looking up the DTD service there can create it and fail.
    val project = data.project
    if (project == null || project.isDefault) {
      Analytics.recordDrop(Analytics.DropReason.NO_PROJECT)
      return
    }
    if (project.isDisposed) {
      Analytics.recordDrop(Analytics.DropReason.PROJECT_DISPOSED)
      return
    }

    ApplicationManager.getApplication().executeOnPooledThread {
      sendAnalyticsEvent(project, data.data)
    }
  }

  internal fun createEventParams(dataMap: Map<String, Any>): JsonObject {
    val params = JsonObject()
    params.addProperty(UnifiedAnalytics.Property.TOOL, getToolName())

    val event = JsonObject()
    event.addProperty(UnifiedAnalytics.Property.EVENT_NAME, IDE_EVENT)

    val evenData = JsonObject()
    for (entry in dataMap) {
      when (val value = entry.value) {
        is String -> evenData.addProperty(entry.key, value)
        is Boolean -> evenData.addProperty(entry.key, value)
        is Int -> evenData.addProperty(entry.key, value)
        else -> Analytics.recordDrop(Analytics.DropReason.UNSUPPORTED_VALUE, entry.key)
      }
    }
    event.add(UnifiedAnalytics.Property.EVENT_DATA, evenData)

    // Note: encoded as a string.
    params.addProperty(UnifiedAnalytics.Property.EVENT, event.toString())
    return params
  }

  private fun sendAnalyticsEvent(project: Project, dataMap: Map<String, Any>) {
    val params = createEventParams(dataMap)

    // TODO (pq): temporary
    // print(params.toString())

    // The project may have started disposing since process() checked it.
    if (project.isDisposed) {
      Analytics.recordDrop(Analytics.DropReason.PROJECT_DISPOSED)
      return
    }
    try {
      DartToolingDaemonService.getInstance(project)
        .sendRequest("${UnifiedAnalytics.SERVICE_NAME}.${UnifiedAnalytics.SEND}", params, true) { response: JsonObject ->
          // Only the error code: the message can echo the event's params.
          val error = response.get("error")
          if (error != null && !error.isJsonNull) {
            val code = error.takeIf { it.isJsonObject }?.asJsonObject?.get("code")?.takeIf { it.isJsonPrimitive }
            Analytics.recordDrop(Analytics.DropReason.DTD_ERROR, code?.asString)
          }
        }
    }
    catch (e: WebSocketException) {
      // The socket closed mid-send (e.g. while the project closes). Telemetry is best effort: don't let this
      // reach the pooled thread's uncaught handler, which logs it as an IDE error.
      Analytics.recordDrop(Analytics.DropReason.SEND_FAILED, e.message)
    }
  }
}

private fun getToolName(): String = toolNameForProductCode(ApplicationInfo.getInstance().build.productCode)

/**
 * Returns the descriptor of the loaded (installed and enabled) plugin with the given [id].
 *
 * Every platform API that returns a plugin descriptor by id (`PluginManagerCore.getPlugin`,
 * `PluginManager.findEnabledPlugin`, ...) is `@ApiStatus.Internal` as of 2026.2. Keep the
 * single internal call here so the verifier baselines carry one entry for it.
 */
private fun findLoadedPlugin(id: String): IdeaPluginDescriptor? {
  val pluginId = PluginId.getId(id)
  return if (PluginManagerCore.isLoaded(pluginId)) PluginManagerCore.getPlugin(pluginId) else null
}

@VisibleForTesting
internal fun toolNameForProductCode(productCode: String): String = when (productCode) {
  "AI" -> "android-studio-plugins"
  else -> "intellij-plugins"
}
