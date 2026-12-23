/*
 * Copyright 2026 The Chromium Authors. All rights reserved.
 * Use of this source code is governed by a BSD-style license that can be
 * found in the LICENSE file.
 */
package com.jetbrains.lang.dart.sdk

import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.io.FileUtil
import com.intellij.ui.components.JBCheckBox
import com.intellij.util.ui.UIUtil
import com.jetbrains.lang.dart.DartCodeInsightFixtureTestCase
import com.jetbrains.lang.dart.lsp.DartRenameFilesWithClasses
import com.jetbrains.lang.dart.ui.BasicComboBoxWithBrowseButton
import java.io.File
import javax.swing.JComponent

/** Tests *Rename files with classes* on the Dart settings page. */
class DartConfigurableRenameFilesTest : DartCodeInsightFixtureTestCase() {

    private lateinit var configurable: DartConfigurable
    private lateinit var page: JComponent

    override fun setUp() {
        super.setUp()
        DartConfigurable.setExperimentalLspFeaturesEnabled(project, true)
        configurable = DartConfigurable(project)
        Disposer.register(testRootDisposable, configurable)
        page = requireNotNull(configurable.createComponent())
        configurable.reset()
    }

    override fun tearDown() {
        try {
            DartRenameFilesWithClasses.set(project, DartRenameFilesWithClasses.NEVER)
            DartConfigurable.setExperimentalLspFeaturesEnabled(project, false)
        }
        catch (e: Throwable) {
            addSuppressedException(e)
        }
        finally {
            super.tearDown()
        }
    }

    fun testApplyAndReset() {
        assertEquals(DartRenameFilesWithClasses.NEVER, combo().selectedItem)
        assertFalse(configurable.isModified)

        combo().selectedItem = DartRenameFilesWithClasses.ASK
        assertTrue(configurable.isModified)
        assertEquals(DartRenameFilesWithClasses.NEVER, DartRenameFilesWithClasses.get(project))

        configurable.apply()
        assertEquals(DartRenameFilesWithClasses.ASK, DartRenameFilesWithClasses.get(project))
        assertFalse(configurable.isModified)

        combo().selectedItem = DartRenameFilesWithClasses.ALWAYS
        configurable.reset()
        assertEquals(DartRenameFilesWithClasses.ASK, combo().selectedItem)
        assertFalse(configurable.isModified)
    }

    fun testEnabledOnlyWithASufficientSdk() {
        selectSdk("3.14.0-257.0.dev")
        assertFalse(combo().isEnabled)

        selectSdk("3.14.0-258.0.dev")
        assertTrue(combo().isEnabled)
    }

    fun testEnabledOnlyWithExperimentalLspFeatures() {
        selectSdk("3.14.0-258.0.dev")

        checkBox("Turn on experimental LSP features").doClick()
        assertFalse(combo().isEnabled)

        checkBox("Turn on experimental LSP features").doClick()
        assertTrue(combo().isEnabled)

        checkBox("Enable Dart support").doClick()
        assertFalse(combo().isEnabled)
    }

    private fun selectSdk(version: String) {
        val sdkHome = FileUtil.createTempDirectory("dart-sdk", null)
        File(sdkHome, "version").writeText(version)
        UIUtil.findComponentsOfType(page, BasicComboBoxWithBrowseButton::class.java).single().editor.item = sdkHome.path
    }

    private fun combo(): ComboBox<*> =
        UIUtil.findComponentsOfType(page, ComboBox::class.java).single { it.selectedItem is DartRenameFilesWithClasses }

    private fun checkBox(text: String): JBCheckBox =
        UIUtil.findComponentsOfType(page, JBCheckBox::class.java).single { it.text.contains(text) }
}
