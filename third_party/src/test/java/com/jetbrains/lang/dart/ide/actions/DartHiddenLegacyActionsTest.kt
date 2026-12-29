/*
 * Copyright 2026 The Chromium Authors. All rights reserved.
 * Use of this source code is governed by a BSD-style license that can be
 * found in the LICENSE file.
 */
package com.jetbrains.lang.dart.ide.actions

import com.intellij.ide.hierarchy.LanguageMethodHierarchy
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.ActionUiKind
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.Presentation
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.util.Computable
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.jetbrains.lang.dart.DartLanguage
import java.util.concurrent.Callable

/**
 * Verifies that legacy-only Sort Members (#716) and Method Hierarchy (#933) are
 * unregistered ahead of the native Dart LSP switchover (#930).
 */
class DartHiddenLegacyActionsTest : BasePlatformTestCase() {

    fun testSortMembersActionIsNotRegistered() {
        assertNull(ActionManager.getInstance().getAction("Dart.DartSortMembers"))
    }

    fun testMethodHierarchyProviderIsNotRegisteredForDart() {
        assertNull(LanguageMethodHierarchy.INSTANCE.forLanguage(DartLanguage.INSTANCE))
    }

    fun testMethodHierarchyActionIsDisabledForDartMethod() {
        myFixture.configureByText("sample.dart", "class Sample { void <caret>run() {} }")
        val action = requireNotNull(ActionManager.getInstance().getAction("MethodHierarchy"))

        val mainMenuPresentation = updateOnBackground(action, ActionPlaces.MAIN_MENU, ActionUiKind.MAIN_MENU)
        assertFalse(mainMenuPresentation.isEnabled)

        val popupPresentation = updateOnBackground(action, ActionPlaces.EDITOR_POPUP, ActionUiKind.POPUP)
        assertFalse(popupPresentation.isEnabled)
        assertFalse(popupPresentation.isVisible)
    }

    private fun updateOnBackground(action: AnAction, place: String, uiKind: ActionUiKind): Presentation {
        val context = SimpleDataContext.builder()
            .add(CommonDataKeys.PROJECT, project)
            .add(CommonDataKeys.EDITOR, myFixture.editor)
            .add(CommonDataKeys.PSI_FILE, myFixture.file)
            .build()
        val event = AnActionEvent.createEvent(action, context, null, place, uiKind, null)
        val future = ApplicationManager.getApplication().executeOnPooledThread(Callable {
            runCatching {
                ApplicationManager.getApplication().runReadAction(Computable {
                    action.update(event)
                    event.presentation
                })
            }
        })
        PlatformTestUtil.waitWithEventsDispatching("Action update did not finish", { future.isDone }, 10)
        return future.get().getOrThrow()
    }
}
