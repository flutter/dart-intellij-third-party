// Copyright 2026 The Chromium Authors. All rights reserved.
// Use of this source code is governed by a BSD-style license that can be found in the LICENSE file.
package com.jetbrains.lang.dart.ide.actions

import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionUiKind
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.PlatformCoreDataKeys
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.TestDialog
import com.intellij.openapi.ui.TestDialogManager
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.newvfs.impl.VfsRootAccess
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.ui.UiInterceptors
import com.jetbrains.lang.dart.DartBundle
import com.jetbrains.lang.dart.analytics.Analytics
import com.jetbrains.lang.dart.analytics.AnalyticsData
import com.jetbrains.lang.dart.ide.actions.DartEditorNotificationsProvider.PubActionsPanel
import com.jetbrains.lang.dart.pubServer.DartWebdev
import com.jetbrains.lang.dart.sdk.DartSdk
import com.jetbrains.lang.dart.sdk.DartSdkLibUtil
import com.jetbrains.lang.dart.sdk.DartSdkUtil
import java.io.File

/**
 * Checks when the pub actions report their analytics events: on the click, or, for the ones that ask first, once the
 * command is about to run.
 */
class DartPubActionAnalyticsTest : BasePlatformTestCase() {
  private var webdevWasActivated = false
  private var buildDialogsShown = 0

  override fun setUp() {
    super.setUp()
    webdevWasActivated = DartWebdev.activated
    myFixture.configureByText("pubspec.yaml", "name: demo\n")
  }

  override fun tearDown() {
    try {
      DartPubActionBase.setIsInProgress(false)
      DartWebdev.activated = webdevWasActivated
    }
    catch (e: Throwable) {
      addSuppressedException(e)
    }
    finally {
      super.tearDown()
    }
  }

  fun testGetUpgradeAndOutdatedReportOnTheClick() {
    // The SDK's dart executable is missing, so each action stops at that question (answered "no") and runs nothing.
    val dartExe = configureSdk(withExecutable = false)
    val asked = answerNo()

    val ids = listOf("Dart.pub.get", "Dart.pub.upgrade", "Dart.pub.outdated")
    for (id in ids) {
      assertActionEvent(id, "EditorPopup", perform(id, "EditorPopup"))
    }
    assertEquals(ids.map { DartBundle.message("dart.sdk.bad.dartpub.path", dartExe.path) }, asked)
  }

  fun testBuildAndCacheRepairReportNothingWithoutTheDartExecutable() {
    val dartExe = configureSdk(withExecutable = false)
    val asked = answerNo()

    assertEmpty(perform(BUILD))
    assertEmpty(perform(CACHE_REPAIR))
    assertEquals(List(2) { DartBundle.message("dart.sdk.bad.dartpub.path", dartExe.path) }, asked)
  }

  fun testCacheRepairReportsOnceConfirmed() {
    configureSdk()
    TestDialogManager.setTestDialog(TestDialog.OK, testRootDisposable)

    assertActionEvent(CACHE_REPAIR, "GoToAction", perform(CACHE_REPAIR, "GoToAction"))
  }

  fun testCacheRepairReportsNothingWhenDeclined() {
    configureSdk()
    val asked = answerNo()

    assertEmpty(perform(CACHE_REPAIR))
    // The confirmation was the only question: the SDK checks passed.
    assertEquals(listOf(DartBundle.message("dart.pub.cache.repair.message")), asked)
  }

  fun testCacheRepairReportsNothingWithoutAnSdk() {
    assertNull(DartSdk.getDartSdk(project))
    // The action only asks whether to set an SDK up (answered "no" here).
    val asked = answerNo()

    assertEmpty(perform(CACHE_REPAIR))
    assertEquals(listOf(DartBundle.message("dart.sdk.is.not.configured")), asked)
  }

  fun testBuildReportsOnceConfirmed() {
    configureSdk()
    DartWebdev.activated = true
    answerBuildDialog(DialogWrapper.OK_EXIT_CODE)

    // The place of the pubspec.yaml banner, whose "Webdev Build" link runs this action.
    assertActionEvent(BUILD, PubActionsPanel.PLACE, perform(BUILD, PubActionsPanel.PLACE))
    assertEquals(1, buildDialogsShown)
  }

  fun testBuildReportsNothingWhenCancelled() {
    configureSdk()
    DartWebdev.activated = true
    answerBuildDialog(DialogWrapper.CANCEL_EXIT_CODE)

    assertEmpty(perform(BUILD))
    assertEquals(1, buildDialogsShown)
  }

  fun testBuildReportsNothingWithoutAnSdk() {
    assertNull(DartSdk.getDartSdk(project))
    val asked = answerNo()

    assertEmpty(perform(BUILD))
    assertEquals(listOf(DartBundle.message("dart.sdk.is.not.configured")), asked)
  }

  /**
   * Sets up a Dart SDK and returns its `dart` executable: an empty file, or missing. No command is started either way:
   * a pub command is marked as in progress, which is where the actions stop.
   */
  private fun configureSdk(withExecutable: Boolean = true): File {
    val home = FileUtil.createTempDirectory("dart-sdk", null)
    Disposer.register(testRootDisposable) { FileUtil.delete(home) }
    FileUtil.writeToFile(File(home, "version"), "3.14.0\n")
    FileUtil.writeToFile(File(home, "lib/core/core.dart"), "")
    val homePath = FileUtil.toSystemIndependentName(home.path)
    if (withExecutable) FileUtil.writeToFile(File(DartSdkUtil.getDartExePath(homePath)), "")
    VfsRootAccess.allowRootAccess(testRootDisposable, homePath)
    // As DartTestUtils.configureDartSdk does, for this SDK.
    ApplicationManager.getApplication().runWriteAction {
      val undoSdk = DartSdkLibUtil.configureDartSdkAndReturnUndoingDisposable(project, homePath)
      Disposer.register(testRootDisposable, undoSdk)
      Disposer.register(testRootDisposable, DartSdkLibUtil.enableDartSdkAndReturnUndoingDisposable(module))
    }
    IndexingTestUtil.waitUntilIndexesAreReady(project)
    val sdk = requireNotNull(DartSdk.getDartSdk(project)) { "The Dart SDK wasn't configured" }
    val dartExe = File(DartSdkUtil.getDartExePath(sdk))
    assertEquals(withExecutable, dartExe.isFile)
    DartPubActionBase.setIsInProgress(true)
    return dartExe
  }

  /** Answers "no" to every message dialog. Returns the list that collects the messages asked. */
  private fun answerNo(): List<String> {
    val asked = mutableListOf<String>()
    TestDialogManager.setTestDialog({ message -> asked += message; TestDialog.NO.show(message) }, testRootDisposable)
    return asked
  }

  private fun answerBuildDialog(exitCode: Int) {
    UiInterceptors.register(object : UiInterceptors.UiInterceptor<DartPubBuildDialog>(DartPubBuildDialog::class.java) {
      override fun doIntercept(component: DartPubBuildDialog) {
        buildDialogsShown++
        component.close(exitCode)
      }
    })
  }

  private fun perform(id: String, place: String = "EditorPopup"): List<AnalyticsData> {
    val action = ActionManager.getInstance().getAction(id)
    assertNotNull("The action must be registered: $id", action)
    val context = SimpleDataContext.builder().add(CommonDataKeys.PROJECT, project)
      .add(PlatformCoreDataKeys.MODULE, module).add(CommonDataKeys.PSI_FILE, myFixture.file).build()
    val events = mutableListOf<AnalyticsData>()
    Analytics.withReportObserver(events::add) {
      action.actionPerformed(AnActionEvent.createEvent(action, context, null, place, ActionUiKind.NONE, null))
    }
    return events
  }

  private fun assertActionEvent(id: String, place: String, events: List<AnalyticsData>) {
    // Exact keys: nothing about the package or the command.
    assertEquals(listOf(mapOf("id" to id, "type" to "action", "place" to place)), events.map { it.data })
    assertSame(project, events.single().project)
  }

  private companion object {
    const val BUILD = "Dart.build"
    const val CACHE_REPAIR = "Dart.pub.cache.repair"
  }
}
