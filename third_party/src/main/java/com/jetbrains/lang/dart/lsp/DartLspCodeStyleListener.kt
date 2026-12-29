/*
 * Copyright 2026 The Chromium Authors. All rights reserved.
 * Use of this source code is governed by a BSD-style license that can be
 * found in the LICENSE file.
 */
package com.jetbrains.lang.dart.lsp

import com.intellij.openapi.components.serviceIfCreated
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.intellij.psi.codeStyle.CodeStyleSettingsChangeEvent
import com.intellij.psi.codeStyle.CodeStyleSettingsListener

internal class DartLspProjectCodeStyleListener(private val project: Project) : CodeStyleSettingsListener {
    override fun codeStyleSettingsChanged(event: CodeStyleSettingsChangeEvent) {
        if (event.virtualFile != null) return
        // An IDE-level scheme can be shared by other projects even when Apply only publishes
        // on the bus of the project whose Settings dialog was used.
        project.reconcileDartLineLength()
        for (other in ProjectManager.getInstance().openProjects) {
            if (other != project) other.reconcileDartLineLength()
        }
    }
}

internal class DartLspApplicationCodeStyleListener : CodeStyleSettingsListener {
    override fun codeStyleSettingsChanged(event: CodeStyleSettingsChangeEvent) {
        if (event.virtualFile != null) return
        ProjectManager.getInstance().openProjects.forEach { it.reconcileDartLineLength() }
    }
}

private fun Project.reconcileDartLineLength() {
    if (!isDisposed) serviceIfCreated<DartLspConfigurationSync>()?.scheduleLineLengthReconciliation()
}
