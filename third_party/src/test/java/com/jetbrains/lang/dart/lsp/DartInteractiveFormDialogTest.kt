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
import com.jetbrains.lang.dart.DartBundle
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
            assertNull("Follow-up command/resolve must omit server-to-client formFields", capturedResolveRequests[0].formFields)
            assertNull("Follow-up command/resolve must omit server-to-client formFields", capturedResolveRequests[1].formFields)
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

    fun testInitialValuesPreferNonNullServerAnswersAndIgnoreNullAnswer() {
        val tempDir = Files.createTempDirectory("dart_form_dialog_init_test")
        try {
            val defaultTarget = tempDir.resolve("default_target.dart")
            val serverAnswerTarget = tempDir.resolve("answer_target.dart")
            val defaultUri = DartInteractiveFormValidator.filePathToUriString(defaultTarget.toString())
            val answerUri = DartInteractiveFormValidator.filePathToUriString(serverAnswerTarget.toString())

            val initialParams = InteractiveExecuteCommandParams(
                command = "refactor.perform",
                formFields = listOf(
                    FormField("flag", "Include helper", FormFieldType(FormFieldType.KIND_BOOL), true, defaultValue = false),
                    FormField("countLong", "Repeat count", FormFieldType(FormFieldType.KIND_NUMBER), true, defaultValue = 3L),
                    FormField("countDouble", "Ratio", FormFieldType(FormFieldType.KIND_NUMBER), true, defaultValue = 3.0),
                    FormField("destination", "Destination file", FormFieldType(FormFieldType.KIND_FILE, filters = listOf("dart")), true, defaultValue = defaultUri),
                ),
                formAnswers = listOf(
                    FormAnswer("destination", answerUri),
                    FormAnswer("countLong", null),
                ),
            )
            val dialog = DartInteractiveFormDialog(project, createFakeResolveServer { it }, "Move", initialParams)
            try {
                val initialValues = dialog.collectRawValues()
                assertEquals(false, initialValues["flag"])
                assertEquals("Null FormAnswer.value must not override field defaultValue", "3", initialValues["countLong"])
                assertEquals("3", initialValues["countDouble"])
                assertEquals(
                    FileUtil.toSystemIndependentName(serverAnswerTarget.toString()),
                    FileUtil.toSystemIndependentName(initialValues["destination"] as String),
                )
            } finally {
                dialog.close(DialogWrapper.CANCEL_EXIT_CODE)
            }
        } finally {
            FileUtil.delete(tempDir.toFile())
        }
    }

    fun testStructuralRebuildDisposesReplacedBrowseFieldAndPreservesEdits() {
        val tempDir = Files.createTempDirectory("dart_form_dialog_rebuild_test")
        try {
            val defaultUri = DartInteractiveFormValidator.filePathToUriString(tempDir.resolve("target.dart").toString())
            val boolField = FormField("flag", "Include helper", FormFieldType(FormFieldType.KIND_BOOL), true, defaultValue = false)
            val fileField = FormField("destination", "Destination file", FormFieldType(FormFieldType.KIND_FILE, filters = listOf("dart")), true, defaultValue = defaultUri)
            val step2Field = FormField("step2Name", "New symbol name", FormFieldType(FormFieldType.KIND_STRING), true, defaultValue = "helperSymbol")

            var turn = 0
            val fakeLspServer = createFakeResolveServer { req ->
                when (++turn) {
                    1 -> null
                    2 -> InteractiveExecuteCommandParams(command = req.command, formFields = listOf(boolField, step2Field))
                    else -> InteractiveExecuteCommandParams(command = req.command, arguments = listOf(mapOf("done" to true)))
                }
            }

            val initialParams = InteractiveExecuteCommandParams(command = "refactor.perform", formFields = listOf(boolField, fileField))
            val dialog = DartInteractiveFormDialog(project, fakeLspServer, "Move", initialParams)
            val initialBrowseField = dialog.fieldComponents["destination"] as TextFieldWithBrowseButton
            var initialBrowseFieldDisposed = false
            Disposer.register(initialBrowseField) { initialBrowseFieldDisposed = true }
            try {
                assertFalse(initialBrowseFieldDisposed)
                (dialog.fieldComponents["flag"] as JBCheckBox).isSelected = true

                // Turn 1: null resolve response retains a retryable dialog-level error across validation ticks.
                dialog.doOKAction()
                assertNull(dialog.finalResolvedParams)
                assertFalse(dialog.isDisposed)
                val nullResponseValidations = dialog.doValidateAll()
                assertEquals(1, nullResponseValidations.size)
                assertEquals(DartBundle.message("dart.refactoring.lsp.no.response"), nullResponseValidations[0].message)
                assertTrue("Dialog-level no-response error must keep OK enabled for retry", nullResponseValidations[0].okEnabled)

                // Turn 2: different formFields -> UI rebuilds, clears dialog error, disposes old browse field, and preserves edit.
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
        } finally {
            FileUtil.delete(tempDir.toFile())
        }
    }

    fun testDialogCloseDisposesBrowseField() {
        val fileField = FormField(
            id = "destination",
            description = "Destination file",
            type = FormFieldType(kind = FormFieldType.KIND_FILE, type = 0),
            required = true,
            defaultValue = "file:///tmp/target.dart",
        )
        val params = InteractiveExecuteCommandParams(command = "refactor.perform", formFields = listOf(fileField))
        val dialog = DartInteractiveFormDialog(project, createFakeResolveServer { it }, "Close Test", params)
        val browseField = dialog.fieldComponents["destination"] as TextFieldWithBrowseButton
        var browseFieldDisposed = false
        Disposer.register(browseField) { browseFieldDisposed = true }
        assertFalse(browseFieldDisposed)
        dialog.close(DialogWrapper.CANCEL_EXIT_CODE)
        assertTrue("TextFieldWithBrowseButton must be disposed when dialog closes", browseFieldDisposed)
    }
}
