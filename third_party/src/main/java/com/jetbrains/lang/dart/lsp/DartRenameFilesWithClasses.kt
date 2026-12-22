/*
 * Copyright 2026 The Chromium Authors. All rights reserved.
 * Use of this source code is governed by a BSD-style license that can be
 * found in the LICENSE file.
 */
package com.jetbrains.lang.dart.lsp

import com.intellij.ide.util.PropertiesComponent
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.NlsContexts
import com.jetbrains.lang.dart.DartBundle
import java.util.function.Supplier

/**
 * Whether the server renames `my_widget.dart` too when the user renames `class MyWidget`.
 *
 * @property serverValue the value of `dart.renameFilesWithClasses` in the server's configuration
 */
enum class DartRenameFilesWithClasses(
    val serverValue: String,
    private val presentableNameSupplier: Supplier<@NlsContexts.ListItem String>,
) {
    NEVER("never", DartBundle.messagePointer("settings.page.rename.files.with.classes.never")),
    ASK("prompt", DartBundle.messagePointer("settings.page.rename.files.with.classes.ask")),
    ALWAYS("always", DartBundle.messagePointer("settings.page.rename.files.with.classes.always"));

    val presentableName: @NlsContexts.ListItem String
        get() = presentableNameSupplier.get()

    companion object {
        private const val PROPERTY_NAME = "dart.rename.files.with.classes"

        @JvmStatic
        fun get(project: Project): DartRenameFilesWithClasses {
            val name = PropertiesComponent.getInstance(project).getValue(PROPERTY_NAME)
            return entries.find { it.name == name } ?: NEVER
        }

        /** Stores [value] and has a running server read it. */
        @JvmStatic
        fun set(project: Project, value: DartRenameFilesWithClasses) {
            PropertiesComponent.getInstance(project).setValue(PROPERTY_NAME, value.name, NEVER.name)
            DartLspConfigurationSync.getInstance(project).pushConfigurationIfChanged()
        }
    }
}
