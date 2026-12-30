/*
 * Copyright 2026 The Chromium Authors. All rights reserved.
 * Use of this source code is governed by a BSD-style license that can be
 * found in the LICENSE file.
 */

package com.jetbrains.lang.dart

import com.intellij.application.options.CodeStyle
import com.intellij.openapi.project.Project
import com.jetbrains.lang.dart.analytics.AnalyticsConstants
import com.jetbrains.lang.dart.analytics.DataValue
import com.jetbrains.lang.dart.flutter.FlutterUtil
import com.jetbrains.lang.dart.folding.DartCodeFoldingSettings
import com.jetbrains.lang.dart.hints.DartClosingLabelsInlayHintsProvider
import com.jetbrains.lang.dart.hints.DartParameterNamesInlayHintsProvider
import com.jetbrains.lang.dart.hints.DartTypesInlayHintsProvider
import com.jetbrains.lang.dart.ide.codeInsight.DartCodeInsightSettings
import com.jetbrains.lang.dart.lsp.DartLspInlayHintsConfiguration
import com.jetbrains.lang.dart.sdk.DartConfigurable
import com.jetbrains.lang.dart.sdk.DartSdkUpdateOption
import kotlinx.coroutines.CancellationException

/**
 * What the analytics events say about the plugin's own settings: the fields that the settings event carries
 * ([values]), and the values of the settings that aren't on/off. Fixed values only: never the SDK's path, the webdev
 * port or the line length itself.
 */
object DartSettingsAnalytics {

  /**
   * The current values of the reported settings, by field name (an `AnalyticsConstants` one), for a project whose
   * Dart SDK is at [sdkHomePath]. A setting whose read throws an `Exception` is left out, so one bad read costs one
   * field and not the event (a cancellation is passed on).
   *
   * Only an `Exception` is swallowed, not any `Throwable`. An `Error` (a platform class that has moved, say, or no
   * memory left) is a fault in the plugin or the IDE, not in one setting: hiding it here would hide the fault. It is
   * left to surface, though it then fails the caller's whole report and not just one field.
   */
  @JvmStatic
  fun values(project: Project, sdkHomePath: String): Map<String, Any> {
    val result = LinkedHashMap<String, Any>()
    // The value's type is the field's, so that a number can't be put under a field that isn't one.
    fun <T : Any> put(field: DataValue<T>, read: () -> T?) {
      try {
        read()?.let { result[field.name] = it }
      }
      catch (e: CancellationException) {
        // (A ProcessCanceledException is one too.)
        throw e
      }
      catch (_: Exception) {
      }
    }

    put(AnalyticsConstants.SDK_UPDATE_CHECK) {
      // The settings page disables the check for a Dart SDK that is part of a Flutter SDK, and doesn't store it.
      if (FlutterUtil.getFlutterRoot(sdkHomePath) != null) null
      else sdkUpdateCheckValue(DartSdkUpdateOption.getDartSdkUpdateOption())
    }
    put(AnalyticsConstants.CUSTOM_WEBDEV_PORT) {
      DartConfigurable.getWebdevPort(project) != DartConfigurable.WEBDEV_PORT_DEFAULT
    }
    put(AnalyticsConstants.INSERT_DEFAULT_ARG_VALUES) {
      DartCodeInsightSettings.getInstance().INSERT_DEFAULT_ARG_VALUES
    }
    put(AnalyticsConstants.COLLAPSE_PARTS) { DartCodeFoldingSettings.getInstance().isCollapseParts }
    put(AnalyticsConstants.COLLAPSE_GENERIC_PARAMETERS) {
      DartCodeFoldingSettings.getInstance().isCollapseGenericParameters
    }
    put(AnalyticsConstants.CLOSING_LABEL_HINTS) {
      DartLspInlayHintsConfiguration.isProviderEnabled(DartClosingLabelsInlayHintsProvider.PROVIDER_ID)
    }
    put(AnalyticsConstants.PARAMETER_NAME_HINTS) { parameterNameHints() }
    put(AnalyticsConstants.TYPE_HINTS) {
      DartLspInlayHintsConfiguration.isProviderEnabled(DartTypesInlayHintsProvider.PROVIDER_ID)
    }
    put(AnalyticsConstants.LINE_LENGTH) {
      lineLengthBucket(CodeStyle.getSettings(project).getCommonSettings(DartLanguage.INSTANCE).RIGHT_MARGIN)
    }
    return result
  }

  /** The reported value of an SDK update option (written out, so that renaming a constant doesn't change it). */
  @JvmStatic
  fun sdkUpdateCheckValue(option: DartSdkUpdateOption): String = when (option) {
    DartSdkUpdateOption.DoNotCheck -> AnalyticsConstants.SDK_UPDATE_CHECK_OFF
    DartSdkUpdateOption.Stable -> AnalyticsConstants.SDK_UPDATE_CHECK_STABLE
    DartSdkUpdateOption.StableAndDev -> AnalyticsConstants.SDK_UPDATE_CHECK_STABLE_AND_DEV
  }

  /** The reported value of a line length: itself for the three common ones, and one value for every other. */
  @JvmStatic
  fun lineLengthBucket(lineLength: Int): String = when (lineLength) {
    80, 100, 120 -> lineLength.toString()
    else -> AnalyticsConstants.LINE_LENGTH_OTHER
  }

  /** Which parameter name hints are on: none, the ones for literal arguments only, or all. */
  private fun parameterNameHints(): String {
    val providerId = DartParameterNamesInlayHintsProvider.PROVIDER_ID
    val onlyLiteralId = DartParameterNamesInlayHintsProvider.ONLY_LITERAL_OPTION_ID
    val inlays = DartLspInlayHintsConfiguration
    return when {
      !inlays.isProviderEnabled(providerId) -> AnalyticsConstants.PARAMETER_NAME_HINTS_NONE
      inlays.isOptionEnabled(onlyLiteralId, providerId) -> AnalyticsConstants.PARAMETER_NAME_HINTS_LITERAL
      else -> AnalyticsConstants.PARAMETER_NAME_HINTS_ALL
    }
  }
}
