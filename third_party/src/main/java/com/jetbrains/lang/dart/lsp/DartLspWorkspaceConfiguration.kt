/*
 * Copyright 2026 The Chromium Authors. All rights reserved.
 * Use of this source code is governed by a BSD-style license that can be
 * found in the LICENSE file.
 */
package com.jetbrains.lang.dart.lsp

import com.google.gson.JsonObject
import com.intellij.application.options.CodeStyle
import com.intellij.openapi.project.Project
import com.jetbrains.lang.dart.DartLanguage

internal object DartLspWorkspaceConfiguration {
    const val SECTION = "dart"
    const val LINE_LENGTH_KEY = "lineLength"

    fun lineLength(project: Project): Int =
        CodeStyle.getSettings(project).getCommonSettings(DartLanguage.INSTANCE).RIGHT_MARGIN

    fun buildDartSection(project: Project): JsonObject =
        DartLspInlayHintsConfiguration.buildDartSection().apply {
            addProperty(LINE_LENGTH_KEY, lineLength(project))
        }
}
