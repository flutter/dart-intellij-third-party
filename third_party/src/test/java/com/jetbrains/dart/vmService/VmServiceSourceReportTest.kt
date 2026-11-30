/*
 * Copyright 2026 The Chromium Authors. All rights reserved.
 * Use of this source code is governed by a BSD-style license that can be
 * found in the LICENSE file.
 */

package com.jetbrains.dart.vmService

import com.jetbrains.lang.dart.ide.runner.server.vmService.vmServiceDrivers.service.VmService
import com.jetbrains.lang.dart.ide.runner.server.vmService.vmServiceDrivers.service.consumer.GetSourceReportConsumer
import com.jetbrains.lang.dart.ide.runner.server.vmService.vmServiceDrivers.service.element.RPCError
import com.jetbrains.lang.dart.ide.runner.server.vmService.vmServiceDrivers.service.element.Sentinel
import com.jetbrains.lang.dart.ide.runner.server.vmService.vmServiceDrivers.service.element.SourceReport
import com.jetbrains.lang.dart.ide.runner.server.vmService.vmServiceDrivers.service.element.SourceReportCoverage
import com.jetbrains.lang.dart.ide.runner.server.vmService.vmServiceDrivers.service.element.SourceReportKind
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

class VmServiceSourceReportTest : VmServiceIntegrationTestBase() {

  fun testLibrariesAlreadyCompiledSkipsForcedCompilation() {
    val service = connectToVmService("source_report.dart", listOf("--pause-isolates-on-exit"))
    val isolateId = awaitVM(service).isolates.single().id
    val libraryUri = awaitPauseExit(service, isolateId).rootLib.uri
    val unusedPrintLine = 2 // print('unused') in source_report.dart

    // Forcing compilation changes the isolate, so request the exemption first.
    val exempted = coverage(service, isolateId, libraryUri, listOf(libraryUri))
    assertTrue("Expected coverage for main()", exempted.any { it.hits.isNotEmpty() })
    assertFalse("The unused function should stay uncompiled", exempted.any { unusedPrintLine in it.misses })

    val forced = coverage(service, isolateId, libraryUri, emptyList())
    assertTrue("The unused function should now have a coverage miss", forced.any { unusedPrintLine in it.misses })
  }

  private fun coverage(
    service: VmService, isolateId: String, libraryUri: String, compiled: List<String>
  ): List<SourceReportCoverage> {
    val result = CompletableFuture<SourceReport>()
    service.getSourceReport(
      isolateId, listOf(SourceReportKind.Coverage), null, null, null, true, true, listOf(libraryUri), compiled,
      object : GetSourceReportConsumer {
        override fun received(response: SourceReport) {
          result.complete(response)
        }

        override fun received(response: Sentinel) {
          result.completeExceptionally(AssertionError("getSourceReport returned ${response.kind}"))
        }

        override fun onError(error: RPCError) {
          result.completeExceptionally(AssertionError("getSourceReport failed: ${error.message}"))
        }
      }
    )
    val report = result.get(RESPONSE_TIMEOUT_SECONDS.toLong(), TimeUnit.SECONDS)
    return report.ranges.filter { report.scripts[it.scriptIndex].uri == libraryUri }.mapNotNull { it.coverage }
  }
}
