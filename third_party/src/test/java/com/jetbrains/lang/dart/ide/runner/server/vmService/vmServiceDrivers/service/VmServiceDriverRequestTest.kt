/*
 * Copyright 2026 The Chromium Authors. All rights reserved.
 * Use of this source code is governed by a BSD-style license that can be
 * found in the LICENSE file.
 */

package com.jetbrains.lang.dart.ide.runner.server.vmService.vmServiceDrivers.service

import com.google.gson.JsonObject
import com.jetbrains.lang.dart.ide.runner.server.vmService.vmServiceDrivers.service.consumer.Consumer
import com.jetbrains.lang.dart.ide.runner.server.vmService.vmServiceDrivers.service.consumer.GetIsolatePauseEventConsumer
import com.jetbrains.lang.dart.ide.runner.server.vmService.vmServiceDrivers.service.consumer.GetPerfettoCpuSamplesConsumer
import com.jetbrains.lang.dart.ide.runner.server.vmService.vmServiceDrivers.service.consumer.GetSourceReportConsumer
import com.jetbrains.lang.dart.ide.runner.server.vmService.vmServiceDrivers.service.consumer.PerfettoTimelineConsumer
import com.jetbrains.lang.dart.ide.runner.server.vmService.vmServiceDrivers.service.element.Event
import com.jetbrains.lang.dart.ide.runner.server.vmService.vmServiceDrivers.service.element.PerfettoCpuSamples
import com.jetbrains.lang.dart.ide.runner.server.vmService.vmServiceDrivers.service.element.PerfettoTimeline
import com.jetbrains.lang.dart.ide.runner.server.vmService.vmServiceDrivers.service.element.RPCError
import com.jetbrains.lang.dart.ide.runner.server.vmService.vmServiceDrivers.service.element.Sentinel
import com.jetbrains.lang.dart.ide.runner.server.vmService.vmServiceDrivers.service.element.SourceReport
import com.jetbrains.lang.dart.ide.runner.server.vmService.vmServiceDrivers.service.element.SourceReportKind
import junit.framework.TestCase

class VmServiceDriverRequestTest : TestCase() {

  private val sourceReportConsumer = object : GetSourceReportConsumer {
    override fun received(response: SourceReport) = Unit
    override fun received(response: Sentinel) = Unit
    override fun onError(error: RPCError) = Unit
  }

  fun testSourceReportSendsAlreadyCompiledLibrariesAlongsideFilters() {
    val service = RecordingVmService()
    val filters = listOf("package:foo/")
    val compiled = listOf("package:foo/a.dart", "package:foo/b.dart")
    service.getSourceReport("isolates/1", listOf(SourceReportKind.Coverage), null, null, null, true, true, filters, compiled, sourceReportConsumer)

    assertEquals("getSourceReport", service.method)
    assertSame(sourceReportConsumer, service.consumer)
    assertEquals("isolates/1", service.params.get("isolateId").asString)
    assertEquals(listOf("Coverage"), service.params.getAsJsonArray("reports").map { it.asString })
    assertTrue(service.params.get("forceCompile").asBoolean)
    assertTrue(service.params.get("reportLines").asBoolean)
    assertEquals(filters, service.params.getAsJsonArray("libraryFilters").map { it.asString })
    assertEquals(compiled, service.params.getAsJsonArray("librariesAlreadyCompiled").map { it.asString })
  }

  fun testSourceReportDistinguishesEmptyAndOmittedLibraries() {
    val service = RecordingVmService()
    val reports = listOf(SourceReportKind.Coverage)
    service.getSourceReport("isolates/1", reports, null, null, null, null, null, null, emptyList(), sourceReportConsumer)
    assertEquals(0, service.params.getAsJsonArray("librariesAlreadyCompiled").size())

    service.getSourceReport("isolates/1", reports, null, null, null, null, null, null, null, sourceReportConsumer)
    assertFalse(service.params.has("librariesAlreadyCompiled"))

    service.getSourceReport("isolates/1", reports, null, null, null, null, null, null, sourceReportConsumer)
    assertFalse(service.params.has("librariesAlreadyCompiled"))

    service.getSourceReport("isolates/1", reports, sourceReportConsumer)
    assertFalse(service.params.has("librariesAlreadyCompiled"))
  }

  fun testIsolatePauseEventRequest() {
    val service = RecordingVmService()
    val consumer = isolatePauseEventConsumer()

    service.getIsolatePauseEvent("isolates/1", consumer)

    assertEquals("getIsolatePauseEvent", service.method)
    assertEquals("isolates/1", service.params.get("isolateId").asString)
    assertEquals(1, service.params.size())
    assertSame(consumer, service.consumer)
  }

  fun testPerfettoTimelineRequestSupportsLongTimestamps() {
    val service = RecordingVmService()
    val consumer = object : PerfettoTimelineConsumer {
      override fun received(response: PerfettoTimeline) = Unit
      override fun onError(error: RPCError) = Unit
    }

    service.getPerfettoVMTimeline(3_000_000_000L, 4_000_000_000L, consumer)

    assertEquals("getPerfettoVMTimeline", service.method)
    assertEquals(3_000_000_000L, service.params.get("timeOriginMicros").asLong)
    assertEquals(4_000_000_000L, service.params.get("timeExtentMicros").asLong)
    assertSame(consumer, service.consumer)
  }

  fun testPerfettoCpuSamplesRequestSupportsLongTimestamps() {
    val service = RecordingVmService()
    val consumer = perfettoCpuSamplesConsumer()

    service.getPerfettoCpuSamples("isolates/1", 3_000_000_000L, 4_000_000_000L, consumer)

    assertEquals("getPerfettoCpuSamples", service.method)
    assertEquals("isolates/1", service.params.get("isolateId").asString)
    assertEquals(3_000_000_000L, service.params.get("timeOriginMicros").asLong)
    assertEquals(4_000_000_000L, service.params.get("timeExtentMicros").asLong)
    assertSame(consumer, service.consumer)
  }

  fun testPerfettoCpuSamplesRequestOmitsOptionalTimestamps() {
    val service = RecordingVmService()
    val consumer = perfettoCpuSamplesConsumer()

    service.getPerfettoCpuSamples("isolates/1", consumer)

    assertEquals("getPerfettoCpuSamples", service.method)
    assertEquals("isolates/1", service.params.get("isolateId").asString)
    assertFalse(service.params.has("timeOriginMicros"))
    assertFalse(service.params.has("timeExtentMicros"))
    assertSame(consumer, service.consumer)
  }

  fun testPerfettoCpuSamplesRequestSupportsOnlyTimeOrigin() {
    val service = RecordingVmService()
    val consumer = perfettoCpuSamplesConsumer()

    service.getPerfettoCpuSamples("isolates/1", 3_000_000_000L, null, consumer)

    assertEquals(3_000_000_000L, service.params.get("timeOriginMicros").asLong)
    assertFalse(service.params.has("timeExtentMicros"))
  }

  fun testPerfettoCpuSamplesRequestSupportsOnlyTimeExtent() {
    val service = RecordingVmService()
    val consumer = perfettoCpuSamplesConsumer()

    service.getPerfettoCpuSamples("isolates/1", null, 4_000_000_000L, consumer)

    assertFalse(service.params.has("timeOriginMicros"))
    assertEquals(4_000_000_000L, service.params.get("timeExtentMicros").asLong)
  }

  private fun perfettoCpuSamplesConsumer(): GetPerfettoCpuSamplesConsumer =
    object : GetPerfettoCpuSamplesConsumer {
      override fun received(response: PerfettoCpuSamples) = Unit
      override fun received(response: Sentinel) = Unit
      override fun onError(error: RPCError) = Unit
    }

  private fun isolatePauseEventConsumer(): GetIsolatePauseEventConsumer =
    object : GetIsolatePauseEventConsumer {
      override fun received(response: Event) = Unit
      override fun received(response: Sentinel) = Unit
      override fun onError(error: RPCError) = Unit
    }

  private class RecordingVmService : VmService() {
    lateinit var method: String
    lateinit var params: JsonObject
    lateinit var consumer: Consumer

    override fun request(method: String, params: JsonObject, consumer: Consumer) {
      this.method = method
      this.params = params
      this.consumer = consumer
    }
  }
}
