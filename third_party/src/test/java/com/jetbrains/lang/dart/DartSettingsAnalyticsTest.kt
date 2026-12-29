// Copyright 2026 The Chromium Authors. All rights reserved.
// Use of this source code is governed by a BSD-style license that can be found in the LICENSE file.
package com.jetbrains.lang.dart

import com.intellij.application.options.CodeStyle
import com.intellij.codeInsight.hints.declarative.DeclarativeInlayHintsSettings
import com.intellij.ide.util.PropertiesComponent
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.jetbrains.lang.dart.folding.DartCodeFoldingSettings
import com.jetbrains.lang.dart.hints.DartClosingLabelsInlayHintsProvider
import com.jetbrains.lang.dart.hints.DartParameterNamesInlayHintsProvider
import com.jetbrains.lang.dart.hints.DartTypesInlayHintsProvider
import com.jetbrains.lang.dart.ide.codeInsight.DartCodeInsightSettings
import com.jetbrains.lang.dart.lsp.DartLspInlayHintsConfiguration
import com.jetbrains.lang.dart.sdk.DartConfigurable
import com.jetbrains.lang.dart.sdk.DartSdkUpdateOption

/**
 * Checks what the settings event says about the plugin's settings: fixed values, read from where each is stored.
 */
class DartSettingsAnalyticsTest : BasePlatformTestCase() {
  private val restore = mutableListOf<() -> Unit>()

  override fun tearDown() {
    try {
      // Most of these settings are IDE-wide, so put back what the tests changed: each on its own, so that one failure
      // doesn't leave the rest changed.
      for (putBack in restore.asReversed()) {
        try {
          putBack()
        }
        catch (e: Throwable) {
          addSuppressedException(e)
        }
      }
      // The inlay settings are reset instead, as the other tests that change them do: putting back the value that was
      // read would store one where there was none, and later tests would no longer see the plugin.xml defaults.
      DeclarativeInlayHintsSettings.getInstance().loadState(DeclarativeInlayHintsSettings.HintsState())
    }
    catch (e: Throwable) {
      addSuppressedException(e)
    }
    finally {
      super.tearDown()
    }
  }

  fun testReportsEachSettingAsItIsSet() {
    set(
      updates = DartSdkUpdateOption.StableAndDev, port = CUSTOM_PORT, insertDefaultArgs = false, collapseParts = false,
      collapseGenerics = true, closingLabels = false, parameterNames = true, onlyLiteral = true, types = true,
      lineLength = 100,
    )
    assertEquals(
      mapOf(
        "sdkUpdateCheck" to "stable_and_dev",
        "customWebdevPort" to true,
        "insertDefaultArgValues" to false,
        "collapseParts" to false,
        "collapseGenericParameters" to true,
        "closingLabelHints" to false,
        "parameterNameHints" to "literal",
        "typeHints" to true,
        "lineLength" to "100",
      ),
      DartSettingsAnalytics.values(project, DART_SDK),
    )

    set(
      updates = DartSdkUpdateOption.DoNotCheck, port = DartConfigurable.WEBDEV_PORT_DEFAULT, insertDefaultArgs = true,
      collapseParts = true, collapseGenerics = false, closingLabels = true, parameterNames = true, onlyLiteral = false,
      types = false, lineLength = 97,
    )
    // Exact maps: the port and the line length themselves aren't in them.
    assertEquals(
      mapOf(
        "sdkUpdateCheck" to "off",
        "customWebdevPort" to false,
        "insertDefaultArgValues" to true,
        "collapseParts" to true,
        "collapseGenericParameters" to false,
        "closingLabelHints" to true,
        "parameterNameHints" to "all",
        "typeHints" to false,
        "lineLength" to "other",
      ),
      DartSettingsAnalytics.values(project, DART_SDK),
    )
  }

  fun testParameterNameHintsAreNoneWhenTheirCheckboxIsOff() {
    // The option under the checkbox is remembered, and doesn't count while the checkbox is off.
    set(parameterNames = false, onlyLiteral = true)

    assertEquals("none", DartSettingsAnalytics.values(project, DART_SDK)["parameterNameHints"])
  }

  fun testTheUpdateCheckIsLeftOutForADartSdkInsideAFlutterSdk() {
    set(updates = DartSdkUpdateOption.Stable)

    val values = DartSettingsAnalytics.values(project, "/sdks/flutter/bin/cache/dart-sdk")

    assertFalse(values.containsKey("sdkUpdateCheck"))
    assertEquals(DartSettingsAnalytics.values(project, DART_SDK) - "sdkUpdateCheck", values)
    assertEquals(8, values.size)
  }

  fun testSdkUpdateCheckValues() {
    assertEquals(
      mapOf(
        DartSdkUpdateOption.DoNotCheck to "off",
        DartSdkUpdateOption.Stable to "stable",
        DartSdkUpdateOption.StableAndDev to "stable_and_dev",
      ),
      DartSdkUpdateOption.entries.associateWith(DartSettingsAnalytics::sdkUpdateCheckValue),
    )
  }

  fun testLineLengthBuckets() {
    assertEquals(
      listOf("80", "100", "120", "other", "other", "other", "other", "other"),
      listOf(80, 100, 120, 79, 81, 0, -1, 1000).map(DartSettingsAnalytics::lineLengthBucket),
    )
  }

  /** Sets the given settings. tearDown puts back each one's value, or resets it. */
  private fun set(
    updates: DartSdkUpdateOption? = null,
    port: Int? = null,
    insertDefaultArgs: Boolean? = null,
    collapseParts: Boolean? = null,
    collapseGenerics: Boolean? = null,
    closingLabels: Boolean? = null,
    parameterNames: Boolean? = null,
    onlyLiteral: Boolean? = null,
    types: Boolean? = null,
    lineLength: Int? = null,
  ) {
    val completion = DartCodeInsightSettings.getInstance()
    val folding = DartCodeFoldingSettings.getInstance()
    val codeStyle = CodeStyle.getSettings(project).getCommonSettings(DartLanguage.INSTANCE)
    val parameterNamesId = DartParameterNamesInlayHintsProvider.PROVIDER_ID
    val onlyLiteralId = DartParameterNamesInlayHintsProvider.ONLY_LITERAL_OPTION_ID

    change(updates, DartSdkUpdateOption::getDartSdkUpdateOption) { DartSdkUpdateOption.setDartSdkUpdateOption(it) }
    change(port, { DartConfigurable.getWebdevPort(project) }) {
      // As DartConfigurable stores it (its setter is private).
      PropertiesComponent.getInstance(project).setValue("dart.webdev.port", it, DartConfigurable.WEBDEV_PORT_DEFAULT)
    }
    change(insertDefaultArgs, { completion.INSERT_DEFAULT_ARG_VALUES }) { completion.INSERT_DEFAULT_ARG_VALUES = it }
    change(collapseParts, { folding.isCollapseParts }) { folding.isCollapseParts = it }
    change(collapseGenerics, { folding.isCollapseGenericParameters }) { folding.isCollapseGenericParameters = it }
    // The inlay settings aren't put back one by one: tearDown resets them.
    val inlays = DartLspInlayHintsConfiguration
    change(closingLabels, { provider(DartClosingLabelsInlayHintsProvider.PROVIDER_ID) }, putBack = false) {
      setProvider(DartClosingLabelsInlayHintsProvider.PROVIDER_ID, it)
    }
    change(parameterNames, { provider(parameterNamesId) }, putBack = false) { setProvider(parameterNamesId, it) }
    change(onlyLiteral, { inlays.isOptionEnabled(onlyLiteralId, parameterNamesId) }, putBack = false) {
      DeclarativeInlayHintsSettings.getInstance().setOptionEnabled(onlyLiteralId, parameterNamesId, it)
    }
    change(types, { provider(DartTypesInlayHintsProvider.PROVIDER_ID) }, putBack = false) {
      setProvider(DartTypesInlayHintsProvider.PROVIDER_ID, it)
    }
    change(lineLength, { codeStyle.RIGHT_MARGIN }) { codeStyle.RIGHT_MARGIN = it }
  }

  private fun <T : Any> change(value: T?, get: () -> T, putBack: Boolean = true, set: (T) -> Unit) {
    if (value == null) return
    val previous = get()
    if (putBack) restore += { set(previous) }
    set(value)
    assertEquals(value, get())
  }

  private fun provider(id: String): Boolean = DartLspInlayHintsConfiguration.isProviderEnabled(id)

  private fun setProvider(id: String, enabled: Boolean) {
    DeclarativeInlayHintsSettings.getInstance().setProviderEnabled(id, enabled)
  }

  private companion object {
    /** A Dart SDK that isn't part of a Flutter SDK. Only the path's shape matters; nothing is read from it. */
    const val DART_SDK = "/sdks/dart-sdk"
    const val CUSTOM_PORT = DartConfigurable.WEBDEV_PORT_DEFAULT + 1
  }
}
