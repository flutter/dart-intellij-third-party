/*
 * Copyright 2026 The Chromium Authors. All rights reserved.
 * Use of this source code is governed by a BSD-style license that can be
 * found in the LICENSE file.
 */
package com.jetbrains.lang.dart.lsp

import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.TextFieldWithBrowseButton
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.io.FileUtil
import com.intellij.platform.dartlsp.api.Lsp4jServer
import com.intellij.platform.dartlsp.api.LspServer
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBTextField
import com.jetbrains.lang.dart.DartCodeInsightFixtureTestCase
import java.lang.reflect.Proxy
import java.nio.file.Files
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

class DartInteractiveFormDialogTest : DartCodeInsightFixtureTestCase() {

    private fun createFakeResolveServer(
        onResolve: (InteractiveExecuteCommandParams) -> InteractiveExecuteCommandParams?,
    ): LspServer {
        val fakeDartServer = Proxy.newProxyInstance(
            DartLanguageServer::class.java.classLoader,
            arrayOf(DartLanguageServer::class.java),
        ) { _, method, args ->
            if (method.name == "resolveCommand") {
                val response = onResolve(args[0] as InteractiveExecuteCommandParams)
                CompletableFuture.completedFuture(response)
            } else {
                null
            }
        } as DartLanguageServer

        return Proxy.newProxyInstance(
            LspServer::class.java.classLoader,
            arrayOf(LspServer::class.java),
        ) { _, method, args ->
            if (method.name == "sendRequestSync") {
                @Suppress("UNCHECKED_CAST")
                val fn = args.first { it is Function1<*, *> } as (Lsp4jServer) -> CompletableFuture<*>
                fn(fakeDartServer).get(5, TimeUnit.SECONDS)
            } else {
                null
            }
        } as LspServer
    }

    fun testMultiTurnServerValidationAndNonStringDefault() {
        var turnCount = 0
        val capturedResolveRequests = mutableListOf<InteractiveExecuteCommandParams>()

        val nameField = FormField(
            id = "name",
            description = "Method name",
            required = true,
            defaultValue = "existingMethod",
            type = FormFieldType(kind = FormFieldType.KIND_STRING),
        )
        val initialResolved = InteractiveExecuteCommandParams(
            command = "refactor.perform",
            arguments = listOf(mapOf("kind" to "extract_method")),
            formFields = listOf(nameField),
        )

        val fakeLspServer = createFakeResolveServer { req ->
            turnCount++
            capturedResolveRequests.add(req)
            if (turnCount == 1) {
                req.copy(
                    formFields = listOf(
                        nameField.copy(error = "A method with name 'existingMethod' already exists."),
                    ),
                )
            } else {
                InteractiveExecuteCommandParams(
                    command = req.command,
                    arguments = listOf(mapOf("kind" to "extract_method", "name" to "freshMethod")),
                    formFields = null,
                )
            }
        }

        val dialog = DartInteractiveFormDialog(project, fakeLspServer, "Extract Method", initialResolved)
        try {
            assertEquals(mapOf("name" to "existingMethod"), dialog.collectRawValues())
            assertTrue(dialog.doValidateAll().isEmpty())

            // Submit 1: server returns field error -> dialog stays open with activeServerErrors populated
            dialog.doOKAction()
            assertNull("Dialog must not finalize when server returns formFields with error", dialog.finalResolvedParams)
            assertEquals("A method with name 'existingMethod' already exists.", dialog.activeServerErrors["name"])
            val validationsAfterTurn1 = dialog.doValidateAll()
            assertEquals(1, validationsAfterTurn1.size)
            assertEquals("A method with name 'existingMethod' already exists.", validationsAfterTurn1[0].message)

            // User edits the text field -> activeServerErrors for "name" is cleared automatically
            val textField = dialog.fieldComponents["name"] as JBTextField
            textField.text = "freshMethod"
            assertNull("Editing the field must clear its activeServerError", dialog.activeServerErrors["name"])
            assertTrue(dialog.doValidateAll().isEmpty())

            // Submit 2: server returns null formFields -> dialog stores finalResolvedParams
            dialog.doOKAction()
            assertNotNull("Dialog must store finalResolvedParams when server returns null formFields", dialog.finalResolvedParams)
            assertEquals(2, capturedResolveRequests.size)
            assertEquals(listOf(FormAnswer("name", "freshMethod")), capturedResolveRequests[1].formAnswers)
        } finally {
            dialog.close(DialogWrapper.CANCEL_EXIT_CODE)
        }

        // Verify non-string defaultValue on a string field is converted via toString()
        val nonStringDefaultParams = InteractiveExecuteCommandParams(
            command = "refactor.perform",
            formFields = listOf(
                FormField(
                    id = "label",
                    description = "Label",
                    required = true,
                    defaultValue = 12345,
                    type = FormFieldType(kind = FormFieldType.KIND_STRING),
                ),
            ),
        )
        val nonStringDialog = DartInteractiveFormDialog(project, fakeLspServer, "Test", nonStringDefaultParams)
        try {
            assertEquals(mapOf("label" to "12345"), nonStringDialog.collectRawValues())
        } finally {
            nonStringDialog.close(DialogWrapper.CANCEL_EXIT_CODE)
        }
    }

    fun testFieldTypesServerAnswersDisposalAndStructuralRebuild() {
        val tempDir = Files.createTempDirectory("dart_form_dialog_test")
        try {
            val defaultTarget = tempDir.resolve("default_target.dart")
            val serverAnswerTarget = tempDir.resolve("answer_target.dart")
            val defaultUri = DartInteractiveFormValidator.filePathToUriString(defaultTarget.toString())
            val answerUri = DartInteractiveFormValidator.filePathToUriString(serverAnswerTarget.toString())

            val boolField = FormField(
                id = "flag",
                description = "Include helper",
                required = true,
                defaultValue = false,
                type = FormFieldType(kind = FormFieldType.KIND_BOOL),
            )
            val numberField = FormField(
                id = "count",
                description = "Repeat count",
                required = true,
                defaultValue = 3.0,
                type = FormFieldType(kind = FormFieldType.KIND_NUMBER),
            )
            val fileField = FormField(
                id = "destination",
                description = "Destination file",
                required = true,
                defaultValue = defaultUri,
                type = FormFieldType(kind = FormFieldType.KIND_FILE, filters = listOf("dart")),
            )
            val step2Field = FormField(
                id = "step2Name",
                description = "New symbol name",
                required = true,
                defaultValue = "helperSymbol",
                type = FormFieldType(kind = FormFieldType.KIND_STRING),
            )

            val initialParams = InteractiveExecuteCommandParams(
                command = "refactor.perform",
                formFields = listOf(boolField, numberField, fileField),
                formAnswers = listOf(FormAnswer("destination", answerUri)),
            )

            var turn = 0
            val fakeLspServer = createFakeResolveServer { req ->
                turn++
                when (turn) {
                    1 -> null
                    2 -> InteractiveExecuteCommandParams(
                        command = req.command,
                        formFields = listOf(boolField, step2Field),
                    )
                    else -> InteractiveExecuteCommandParams(
                        command = req.command,
                        arguments = listOf(mapOf("done" to true)),
                        formFields = null,
                    )
                }
            }

            val dialog = DartInteractiveFormDialog(project, fakeLspServer, "Move", initialParams)
            val initialBrowseField = dialog.fieldComponents["destination"] as TextFieldWithBrowseButton
            var initialBrowseFieldDisposed = false
            Disposer.register(initialBrowseField) { initialBrowseFieldDisposed = true }
            try {
                val initialValues = dialog.collectRawValues()
                assertEquals(false, initialValues["flag"])
                assertEquals("3", initialValues["count"])
                assertEquals(
                    FileUtil.toSystemIndependentName(serverAnswerTarget.toString()),
                    FileUtil.toSystemIndependentName(initialValues["destination"] as String),
                )
                assertFalse(initialBrowseFieldDisposed)

                (dialog.fieldComponents["flag"] as JBCheckBox).isSelected = true

                // Turn 1: null resolve response leaves dialog open without finalizing.
                dialog.doOKAction()
                assertNull(dialog.finalResolvedParams)
                assertFalse(dialog.isDisposed)

                // Turn 2: different formFields -> UI rebuilds and disposes old browse field.
                dialog.doOKAction()
                assertNull(dialog.finalResolvedParams)
                assertTrue("Replaced TextFieldWithBrowseButton must be disposed on rebuild", initialBrowseFieldDisposed)
                assertEquals(setOf("flag", "step2Name"), dialog.fieldComponents.keys)
                assertEquals(mapOf("flag" to true, "step2Name" to "helperSymbol"), dialog.collectRawValues())
                assertTrue(dialog.doValidateAll().isEmpty())

                // Turn 3: server completes form -> finalResolvedParams populated.
                dialog.doOKAction()
                assertNotNull(dialog.finalResolvedParams)
            } finally {
                dialog.close(DialogWrapper.CANCEL_EXIT_CODE)
            }

            val closeDialog = DartInteractiveFormDialog(project, fakeLspServer, "Close Test", initialParams)
            val closeBrowseField = closeDialog.fieldComponents["destination"] as TextFieldWithBrowseButton
            var closeBrowseFieldDisposed = false
            Disposer.register(closeBrowseField) { closeBrowseFieldDisposed = true }
            assertFalse(closeBrowseFieldDisposed)
            closeDialog.close(DialogWrapper.CANCEL_EXIT_CODE)
            assertTrue("TextFieldWithBrowseButton must be disposed when dialog closes", closeBrowseFieldDisposed)
        } finally {
            FileUtil.delete(tempDir.toFile())
        }
    }
}
