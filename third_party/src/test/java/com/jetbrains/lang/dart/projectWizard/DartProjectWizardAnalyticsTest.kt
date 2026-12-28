/*
 * Copyright 2026 The Chromium Authors. All rights reserved.
 * Use of this source code is governed by a BSD-style license that can be
 * found in the LICENSE file.
 */

package com.jetbrains.lang.dart.projectWizard

import com.intellij.openapi.module.Module
import com.intellij.openapi.roots.ModifiableRootModel
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.jetbrains.lang.dart.DartSettingsAnalyticsService
import com.jetbrains.lang.dart.analytics.Analytics
import com.jetbrains.lang.dart.analytics.AnalyticsData
import com.jetbrains.lang.dart.util.DartTestUtils
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList

/** The project wizard reports a `dart_create` analytics event for the project or module it sets up. */
class DartProjectWizardAnalyticsTest : BasePlatformTestCase() {
  private val events = CopyOnWriteArrayList<AnalyticsData>()
  private lateinit var service: DartSettingsAnalyticsService

  override fun setUp() {
    super.setUp()
    service = DartSettingsAnalyticsService.getInstance(project)
    service.resetForTests() // The light project, and so this service, is shared with other tests.
    service.reportEventForTests = { events.add(it) }
    // Dart support is usable, so the event isn't kept waiting (DartSettingsAnalyticsServiceTest covers the wait).
    DartTestUtils.configureDartSdk(module, testRootDisposable, false)
  }

  override fun tearDown() {
    try {
      service.resetForTests()
    }
    finally {
      super.tearDown()
    }
  }

  fun testReportsTheTemplateOnceItsContentIsGenerated() {
    generateContent(FakeDartCreateTemplate("console") { emptyList() })

    assertEvent("console", "success")
  }

  fun testReportsAnErrorWhenDartCreateFails() {
    // The wizard expects this failure, and leaves the project empty.
    generateContent(FakeDartCreateTemplate("package") { throw IOException("dart create failed") })

    assertEvent("package", "error")
  }

  fun testReportsAnErrorWhenGeneratingTheContentFailsUnexpectedly() {
    val failure = IllegalStateException("not an IOException")

    try {
      generateContent(FakeDartCreateTemplate("web") { throw failure })
      fail("The failure should not be swallowed")
    }
    catch (e: IllegalStateException) {
      assertSame(failure, e)
    }

    assertEvent("web", "error")
  }

  fun testReportsNoTemplateWhenNoSampleContentIsCreated() {
    // Not an SDK path, so the wizard leaves the SDK configured in setUp alone.
    withRootModel { DartModuleBuilder.setupProject(it, newProjectDir(), DartProjectWizardData("", null)) }

    assertEvent("none", "success")
  }

  fun testATemplateThePluginDoesNotKnowIsReportedAsOther() {
    // Template ids come from the SDK's `dart create --list-templates`.
    generateContent(FakeDartCreateTemplate("my-company-template") { emptyList() })

    assertEvent("other", "success")
  }

  fun testATemplateCannotReportFreeText() {
    // None of the plugin's templates does this, and no other plugin's can; the wizard checks the value anyway.
    val template: DartProjectTemplate = object : DartProjectTemplate("A name", "A description") {
      override fun getAnalyticsId(): String = "My Secret Project"

      override fun generateProject(sdkRoot: String, module: Module, baseDir: VirtualFile): Collection<VirtualFile> =
        emptyList()
    }
    // The override applies: "other" below isn't just the default.
    assertEquals("My Secret Project", template.analyticsId)

    generateContent(template)

    assertEvent("other", "success")
  }

  fun testTheBuiltInTemplateIsReportedByName() {
    val template = object : CmdLineAppTemplate() {
      override fun generateProject(sdkRoot: String, module: Module, baseDir: VirtualFile): Collection<VirtualFile> =
        emptyList()
    }

    generateContent(template)

    assertEvent("builtin_cmdline", "success")
  }

  fun testTemplateAnalyticsIds() {
    for (id in listOf("cli", "console", "console-simple", "package", "server-shelf", "web")) {
      assertEquals(id, FakeDartCreateTemplate(id) { emptyList() }.analyticsId)
    }
    assertEquals("other", FakeDartCreateTemplate("my-company-template") { emptyList() }.analyticsId)
    assertEquals("builtin_cmdline", CmdLineAppTemplate().analyticsId)
    // The default, for a template class the plugin doesn't know.
    val unknownTemplate = object : DartProjectTemplate("A name", "A description") {
      override fun generateProject(sdkRoot: String, module: Module, baseDir: VirtualFile): Collection<VirtualFile> =
        emptyList()
    }
    assertEquals("other", unknownTemplate.analyticsId)
  }

  /** Runs the wizard's content generation with [template], on this thread (the wizard runs it on a pooled one). */
  private fun generateContent(template: DartProjectTemplate) {
    DartModuleBuilder.generateProjectContent(module, newProjectDir(), DartProjectWizardData("", template), template)
  }

  private fun withRootModel(action: (ModifiableRootModel) -> Unit) {
    val model = ModuleRootManager.getInstance(module).modifiableModel
    try {
      action(model)
    }
    finally {
      model.dispose()
    }
  }

  private fun newProjectDir(): VirtualFile = myFixture.tempDirFixture.findOrCreateDir("new_project")

  /** Waits for the one event the wizard reports, and checks its fields: these, and nothing else. */
  private fun assertEvent(template: String, outcome: String) {
    PlatformTestUtil.waitWithEventsDispatching("The project wizard event wasn't reported", { events.isNotEmpty() }, 10)
    val event = events.single()
    assertEquals(
      mapOf(
        "id" to "dart_create",
        "type" to "project_wizard",
        "template" to template,
        "outcome" to outcome,
        "productCode" to Analytics.productCode,
      ),
      event.data,
    )
    assertSame(project, event.project)
  }

  /** A `dart create` template with the given id, whose content generation is replaced by [generate]. */
  private class FakeDartCreateTemplate(id: String, private val generate: () -> Collection<VirtualFile>) :
    DartCreateProjectTemplate(DartCreate(), DartCreate.DartCreateTemplate(id, "A label", "A description", null)) {

    override fun generateProject(sdkRoot: String, module: Module, baseDir: VirtualFile): Collection<VirtualFile> =
      generate()
  }
}
