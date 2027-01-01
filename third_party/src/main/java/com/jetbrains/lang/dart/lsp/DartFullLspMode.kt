/*
 * Copyright 2026 The Chromium Authors. All rights reserved.
 * Use of this source code is governed by a BSD-style license that can be
 * found in the LICENSE file.
 */
package com.jetbrains.lang.dart.lsp

import com.intellij.openapi.application.ApplicationManager
import org.jetbrains.annotations.TestOnly

/**
 * Reports whether the Dart plugin runs the Dart Analysis Server natively in Full LSP mode
 * (`dart language-server --protocol=lsp` over StdIO via the JetBrains LSP client).
 *
 * Full LSP mode is unconditionally enabled for all Dart SDK versions.
 * In unit test mode, [isEnabled] defaults to `false` unless [enabledInTests] is set so
 * untouched legacy DAS and bridge tests remain unaffected until legacy code is deleted.
 */
object DartFullLspMode {
    /**
     * Test-only override for [isEnabled]. When `null` in unit test mode, [isEnabled] returns `false`.
     */
    @TestOnly
    @Volatile
    @JvmField
    var enabledInTests: Boolean? = null

    @JvmStatic
    fun isEnabled(): Boolean {
        enabledInTests?.let { return it }
        return !ApplicationManager.getApplication().isUnitTestMode
    }
}
