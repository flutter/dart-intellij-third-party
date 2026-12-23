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
    const val RENAME_FILES_WITH_CLASSES_KEY = "renameFilesWithClasses"

    // A negative Dart-specific margin is not a width. Let the formatter select its default.
    fun lineLength(project: Project): Int? =
        CodeStyle.getSettings(project).getCommonSettings(DartLanguage.INSTANCE).RIGHT_MARGIN.takeIf { it >= 0 }

    fun buildDartSection(project: Project): JsonObject =
        JsonObject().apply {
            add(DartLspInlayHintsConfiguration.INLAY_HINTS_KEY, DartLspInlayHintsConfiguration.buildInlayHints())
            lineLength(project)?.let { addProperty(LINE_LENGTH_KEY, it) }
            addProperty(RENAME_FILES_WITH_CLASSES_KEY, DartRenameFilesWithClasses.get(project).serverValue)
        }
}
