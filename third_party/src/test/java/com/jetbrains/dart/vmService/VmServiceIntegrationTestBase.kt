/*
 * Copyright 2026 The Chromium Authors. All rights reserved.
 * Use of this source code is governed by a BSD-style license that can be
 * found in the LICENSE file.
 */

package com.jetbrains.dart.vmService

import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.execution.process.KillableProcessHandler
import com.intellij.execution.process.ProcessEvent
import com.intellij.execution.process.ProcessListener
import com.intellij.openapi.util.Key
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.util.io.BaseOutputReader
import com.jetbrains.lang.dart.ide.runner.server.vmService.vmServiceDrivers.service.VmService
import com.jetbrains.lang.dart.ide.runner.server.vmService.vmServiceDrivers.service.VmServiceListener
import com.jetbrains.lang.dart.ide.runner.server.vmService.vmServiceDrivers.service.consumer.GetIsolateConsumer
import com.jetbrains.lang.dart.ide.runner.server.vmService.vmServiceDrivers.service.consumer.SuccessConsumer
import com.jetbrains.lang.dart.ide.runner.server.vmService.vmServiceDrivers.service.consumer.VMConsumer
import com.jetbrains.lang.dart.ide.runner.server.vmService.vmServiceDrivers.service.element.Event
import com.jetbrains.lang.dart.ide.runner.server.vmService.vmServiceDrivers.service.element.EventKind
import com.jetbrains.lang.dart.ide.runner.server.vmService.vmServiceDrivers.service.element.Isolate
import com.jetbrains.lang.dart.ide.runner.server.vmService.vmServiceDrivers.service.element.RPCError
import com.jetbrains.lang.dart.ide.runner.server.vmService.vmServiceDrivers.service.element.Sentinel
import com.jetbrains.lang.dart.ide.runner.server.vmService.vmServiceDrivers.service.element.Success
import com.jetbrains.lang.dart.ide.runner.server.vmService.vmServiceDrivers.service.element.VM
import com.jetbrains.lang.dart.sdk.DartSdkUtil
import com.jetbrains.lang.dart.util.DartTestUtils
import java.nio.charset.StandardCharsets
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicReference
import java.util.regex.Pattern

abstract class VmServiceIntegrationTestBase : BasePlatformTestCase() {

  protected companion object {
    private const val CONNECT_TIMEOUT_SECONDS = 5
    const val RESPONSE_TIMEOUT_SECONDS = 5
  }

  private var processHandler: KillableProcessHandler? = null
  private var vmService: VmService? = null

  override fun setUp() {
    super.setUp()
    DartTestUtils.configureDartSdk(module, myFixture.projectDisposable, true)
  }

  override fun tearDown() {
    try {
      try {
        vmService?.disconnect()
      } finally {
        processHandler?.killProcess()
      }
    } finally {
      super.tearDown()
    }
  }

  protected fun connectToVmService(
    scriptName: String = "hello.dart",
    vmOptions: List<String> = listOf("--pause-isolates-on-start")
  ): VmService {
    val service = VmService.connect(launchDartProcessAndGetWsUri(scriptName, vmOptions))
    vmService = service
    return service
  }

  protected fun awaitVM(service: VmService): VM {
    val latch = CountDownLatch(1)
    val result = AtomicReference<VM>()
    val failure = AtomicReference<String>()
    service.getVM(object : VMConsumer {
      override fun received(response: VM) {
        result.set(response)
        latch.countDown()
      }

      override fun onError(error: RPCError) {
        failure.set("getVM failed: ${error.message}")
        latch.countDown()
      }
    })
    waitForLatch("getVM should respond", latch, RESPONSE_TIMEOUT_SECONDS)
    return requireNotNull(result.get()) { failure.get() ?: "getVM returned no result" }
  }

  protected fun awaitIsolate(service: VmService, isolateId: String): Isolate {
    val latch = CountDownLatch(1)
    val result = AtomicReference<Isolate>()
    val failure = AtomicReference<String>()
    service.getIsolate(isolateId, object : GetIsolateConsumer {
      override fun received(response: Isolate) {
        result.set(response)
        latch.countDown()
      }

      override fun received(response: Sentinel) {
        failure.set("getIsolate returned sentinel ${response.kind}")
        latch.countDown()
      }

      override fun onError(error: RPCError) {
        failure.set("getIsolate failed: ${error.message}")
        latch.countDown()
      }
    })
    waitForLatch("getIsolate should respond", latch, RESPONSE_TIMEOUT_SECONDS)
    return requireNotNull(result.get()) { failure.get() ?: "getIsolate returned no result" }
  }

  protected fun awaitDebugStreamSubscription(service: VmService) {
    val latch = CountDownLatch(1)
    val failure = AtomicReference<String>()
    service.streamListen(VmService.DEBUG_STREAM_ID, object : SuccessConsumer {
      override fun received(response: Success) = latch.countDown()

      override fun onError(error: RPCError) {
        failure.set("streamListen(Debug) failed: ${error.message}")
        latch.countDown()
      }
    })
    waitForLatch("streamListen(Debug) should respond", latch, RESPONSE_TIMEOUT_SECONDS)
    val error = failure.get()
    if (error != null) fail(error)
  }

  protected fun awaitPauseExit(service: VmService, isolateId: String): Isolate {
    val pauseExit = CountDownLatch(1)
    val connectionFailure = AtomicReference<String>()
    val listener = object : VmServiceListener {
      override fun connectionOpened() = Unit

      override fun received(streamId: String, event: Event) {
        if (streamId == VmService.DEBUG_STREAM_ID &&
            event.isolate?.id == isolateId &&
            event.kind == EventKind.PauseExit) {
          pauseExit.countDown()
        }
      }

      override fun connectionClosed() {
        connectionFailure.set("VM service connection closed before the workload paused at exit")
        pauseExit.countDown()
      }
    }

    service.addVmServiceListener(listener)
    try {
      awaitDebugStreamSubscription(service)
      val isolate = awaitIsolate(service, isolateId)
      if (isolate.pauseEvent.kind == EventKind.PauseExit) return isolate

      waitForLatch("The workload should pause at exit", pauseExit, RESPONSE_TIMEOUT_SECONDS)
      connectionFailure.get()?.let { fail(it) }
      return awaitIsolate(service, isolateId)
    } finally {
      service.removeVmServiceListener(listener)
    }
  }

  protected fun waitForLatch(message: String, latch: CountDownLatch, timeoutSeconds: Int) {
    PlatformTestUtil.waitWithEventsDispatching(message, { latch.count == 0L }, timeoutSeconds)
  }

  /**
   * Launches a Dart script with the VM service enabled and parses the `ws://` URI from stdout.
   * See DartCommandLineRunningState.java.
   */
  private fun launchDartProcessAndGetWsUri(scriptName: String, vmOptions: List<String>): String {
    val sdkHome = requireNotNull(System.getProperty("dart.sdk") ?: System.getenv("dart.sdk")) {
      "dart.sdk system property must be set"
    }
    val script = "${DartTestUtils.BASE_TEST_DATA_PATH}/vmService/$scriptName"

    val commandLine = GeneralCommandLine().withWorkDirectory(sdkHome)
    commandLine.exePath = DartSdkUtil.getDartExePath(sdkHome)
    commandLine.charset = StandardCharsets.UTF_8
    commandLine.addParameter("--enable-vm-service:0")
    for (option in vmOptions) {
      commandLine.addParameter(option)
    }
    commandLine.addParameter("run")
    commandLine.addParameter(script)

    val wsUri = AtomicReference<String>()
    val uriLatch = CountDownLatch(1)

    val handler = object : KillableProcessHandler(commandLine) {
      override fun readerOptions(): BaseOutputReader.Options = BaseOutputReader.Options.forMostlySilentProcess()
    }
    processHandler = handler

    // Matches: "The Dart VM service is listening on http://127.0.0.1:1234/abc=/"
    val vmServiceLaunchUriPattern: Pattern =
      Pattern.compile("listening on (http://[\\d.]+:\\d+/[\\w=/-]*)")

    handler.addProcessListener(object : ProcessListener {
      override fun onTextAvailable(event: ProcessEvent, outputType: Key<*>) {
        if (uriLatch.count == 0L) return
        val matcher = vmServiceLaunchUriPattern.matcher(event.text)
        if (matcher.find()) {
          wsUri.set(httpToWs(matcher.group(1)))
          uriLatch.countDown()
        }
      }
    })
    handler.startNotify()

    waitForLatch(
      "Did not receive a VM service URI within ${CONNECT_TIMEOUT_SECONDS}s",
      uriLatch,
      CONNECT_TIMEOUT_SECONDS
    )
    return requireNotNull(wsUri.get()) { "Failed to parse VM service URI" }
  }

  // "http://127.0.0.1:1234/abc=/" -> "ws://127.0.0.1:1234/abc=/ws"
  private fun httpToWs(httpUri: String): String {
    val trimmed = httpUri.removeSuffix("/")
    return "ws" + trimmed.removePrefix("http") + "/ws"
  }
}
