/*
 * Copyright 2026 The Chromium Authors. All rights reserved.
 * Use of this source code is governed by a BSD-style license that can be
 * found in the LICENSE file.
 */
package com.jetbrains.lang.dart.lsp

import com.intellij.openapi.Disposable
import com.intellij.openapi.fileChooser.FileChooserDescriptor
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.TextFieldWithBrowseButton
import com.intellij.openapi.ui.ValidationInfo
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.NlsContexts
import com.intellij.platform.dartlsp.api.LspServer
import com.intellij.ui.DocumentAdapter
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBTextField
import com.intellij.util.ui.FormBuilder
import com.jetbrains.lang.dart.DartBundle
import org.jetbrains.annotations.VisibleForTesting
import java.awt.BorderLayout
import java.util.concurrent.CompletableFuture
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.event.DocumentEvent
import javax.swing.text.Document

internal data class CommandResolveResult(
    val params: InteractiveExecuteCommandParams?,
    val cancelled: Boolean,
)

internal fun resolveCommandWithProgress(
    project: Project,
    server: LspServer,
    @NlsContexts.DialogTitle progressTitle: String,
    params: InteractiveExecuteCommandParams,
): CommandResolveResult {
    var resolved: InteractiveExecuteCommandParams? = null
    val completed = ProgressManager.getInstance().runProcessWithProgressSynchronously(
        {
            resolved = server.sendRequestSync { lspServer ->
                (lspServer as? DartLanguageServer)?.resolveCommand(params)
                    ?: CompletableFuture.completedFuture(params)
            }
        },
        progressTitle,
        true,
        project,
    )
    return CommandResolveResult(params = if (completed) resolved else null, cancelled = !completed)
}

/**
 * Modal dialog that renders [FormField] controls for Dart LSP interactive commands (`command/resolve`).
 */
internal class DartInteractiveFormDialog(
    private val project: Project,
    private val server: LspServer,
    @NlsContexts.DialogTitle private val dialogTitle: String,
    initialParams: InteractiveExecuteCommandParams,
) : DialogWrapper(project, true) {

    @VisibleForTesting
    internal var currentParams: InteractiveExecuteCommandParams = initialParams
        private set
    private var fields: List<FormField> = initialParams.formFields.orEmpty()
    private val formContainer: JPanel = JPanel(BorderLayout())
    private var fieldsDisposable: Disposable? = null
    @VisibleForTesting
    internal val activeServerErrors: MutableMap<String, String> = mutableMapOf()
    private var activeDialogError: String? = null
    @VisibleForTesting
    internal val fieldComponents: MutableMap<String, JComponent> = linkedMapOf()
    private val focusTargets: MutableMap<String, JComponent> = linkedMapOf()

    internal var finalResolvedParams: InteractiveExecuteCommandParams? = null
        private set

    init {
        title = dialogTitle
        populateServerErrors(fields)
        init()
        initValidation()
    }

    private fun populateServerErrors(formFields: List<FormField>) {
        activeServerErrors.clear()
        for (field in formFields) {
            val error = field.error
            if (!error.isNullOrBlank()) {
                activeServerErrors[field.id] = error
            }
        }
    }

    override fun createCenterPanel(): JComponent {
        rebuildFormPanel(
            serverAnswersById = nonNullServerAnswers(currentParams),
            previousRawValues = emptyMap(),
            previousKindById = emptyMap(),
        )
        return formContainer
    }

    private fun rebuildFormPanel(
        serverAnswersById: Map<String, Any>,
        previousRawValues: Map<String, Any?>,
        previousKindById: Map<String, String>,
    ) {
        fieldsDisposable?.let { Disposer.dispose(it) }
        val newFieldsDisposable = Disposer.newDisposable("DartInteractiveFormDialog.fields")
        Disposer.register(disposable, newFieldsDisposable)
        fieldsDisposable = newFieldsDisposable

        fieldComponents.clear()
        focusTargets.clear()

        val builder = FormBuilder.createFormBuilder()
        for (field in fields) {
            val (initialValue, isRawUiValue) = when {
                field.id in serverAnswersById -> serverAnswersById[field.id] to false
                previousKindById[field.id] == field.type.kind && field.id in previousRawValues ->
                    previousRawValues[field.id] to true
                else -> field.defaultValue to false
            }
            addFieldRow(builder, field, initialValue, isRawUiValue, newFieldsDisposable)
        }

        formContainer.removeAll()
        formContainer.add(builder.panel, BorderLayout.CENTER)
        formContainer.revalidate()
        formContainer.repaint()
    }

    private fun addFieldRow(
        builder: FormBuilder,
        field: FormField,
        initialValue: Any?,
        isRawUiValue: Boolean,
        parentDisposable: Disposable,
    ) {
        when (field.type.kind) {
            FormFieldType.KIND_BOOL -> addBoolField(builder, field, initialValue)
            FormFieldType.KIND_FILE -> addFileField(builder, field, initialValue, isRawUiValue, parentDisposable)
            FormFieldType.KIND_NUMBER -> {
                val text = if (isRawUiValue) {
                    (initialValue as? String).orEmpty()
                } else {
                    DartInteractiveFormValidator.formatNumberDefault(initialValue)
                }
                addTextField(builder, field, text)
            }
            else -> addTextField(builder, field, initialValue?.toString().orEmpty())
        }
    }

    private fun addBoolField(builder: FormBuilder, field: FormField, initialValue: Any?) {
        val checkBox = JBCheckBox(field.description, initialValue as? Boolean ?: false)
        checkBox.addActionListener {
            activeServerErrors.remove(field.id)
            activeDialogError = null
        }
        fieldComponents[field.id] = checkBox
        focusTargets[field.id] = checkBox
        builder.addComponent(checkBox)
    }

    private fun addFileField(
        builder: FormBuilder,
        field: FormField,
        initialValue: Any?,
        isRawUiValue: Boolean,
        parentDisposable: Disposable,
    ) {
        val initialPath = if (isRawUiValue) (initialValue as? String).orEmpty()
        else DartInteractiveFormValidator.uriStringToFilePath(initialValue as? String)
        val fileTypeFlags = field.type.type ?: FormFieldType.FILE_TYPE_REGULAR
        val rawChooseFiles = (fileTypeFlags and FormFieldType.FILE_TYPE_REGULAR) != 0
        val chooseFolders = (fileTypeFlags and FormFieldType.FILE_TYPE_DIRECTORY) != 0
        val chooseFiles = if (!rawChooseFiles && !chooseFolders) true else rawChooseFiles
        val descriptor = FileChooserDescriptor(chooseFiles, chooseFolders, false, false, false, false)
            .withTitle(field.description)
        val filters = field.type.filters?.filter { it.isNotBlank() }.orEmpty()
        if (filters.isNotEmpty() && chooseFiles && !chooseFolders) {
            descriptor.withExtensionFilter(filters.joinToString(", ") { ".$it" }, *filters.toTypedArray())
        }
        val browseField = TextFieldWithBrowseButton()
        Disposer.register(parentDisposable, browseField)
        browseField.text = initialPath
        browseField.addBrowseFolderListener(project, descriptor)
        clearServerErrorOnEdit(browseField.textField.document, field.id)
        fieldComponents[field.id] = browseField
        focusTargets[field.id] = browseField.textField
        builder.addLabeledComponent(fieldLabel(field.description), browseField)
    }

    private fun addTextField(builder: FormBuilder, field: FormField, initialText: String) {
        val textField = JBTextField(initialText, 25)
        clearServerErrorOnEdit(textField.document, field.id)
        fieldComponents[field.id] = textField
        focusTargets[field.id] = textField
        builder.addLabeledComponent(fieldLabel(field.description), textField)
    }

    private fun clearServerErrorOnEdit(document: Document, fieldId: String) {
        document.addDocumentListener(object : DocumentAdapter() {
            override fun textChanged(e: DocumentEvent) {
                activeServerErrors.remove(fieldId)
                activeDialogError = null
            }
        })
    }

    override fun getPreferredFocusedComponent(): JComponent? {
        return focusTargets.values.firstOrNull()
    }

    @VisibleForTesting
    internal fun collectRawValues(): Map<String, Any?> {
        val values = linkedMapOf<String, Any?>()
        for (field in fields) {
            val component = fieldComponents[field.id]
            values[field.id] = when (component) {
                is JBCheckBox -> component.isSelected
                is TextFieldWithBrowseButton -> component.text
                is JBTextField -> component.text
                else -> null
            }
        }
        return values
    }

    // Widened to public for unit tests (Kotlin disallows `internal` overrides of Java `protected` methods).
    @VisibleForTesting
    public override fun doValidateAll(): List<ValidationInfo> {
        val rawValues = collectRawValues()
        val results = mutableListOf<ValidationInfo>()
        val basePath = project.basePath
        for (field in fields) {
            val focusTarget = focusTargets[field.id] ?: fieldComponents[field.id]
            val info = DartInteractiveFormValidator.validateFieldInput(
                field = field,
                rawValue = rawValues[field.id],
                activeServerError = activeServerErrors[field.id],
                component = focusTarget,
                basePath = basePath,
            )
            if (info != null) {
                results.add(info)
            }
        }
        // Keep dialog-level errors in doValidateAll() so DialogWrapper's 300ms validation timer does not clear them;
        // withOKEnabled() lets the user retry submission without having to edit a field first.
        activeDialogError?.let { results.add(ValidationInfo(it, null).withOKEnabled()) }
        return results
    }

    // Widened to public for unit tests (Kotlin disallows `internal` overrides of Java `protected` methods).
    @VisibleForTesting
    public override fun doOKAction() {
        activeDialogError = null
        val validationInfos = doValidateAll()
        if (validationInfos.any { !it.okEnabled }) {
            updateErrorInfo(validationInfos)
            return
        }

        val previousFields = fields
        val previousRawValues = collectRawValues()
        val previousKindById = previousFields.associate { it.id to it.type.kind }
        val answers = DartInteractiveFormValidator.collectFormAnswers(previousFields, previousRawValues, project.basePath)
        val resolveResult = resolveCommandWithProgress(
            project = project,
            server = server,
            progressTitle = dialogTitle,
            // Omit server-to-client formFields on follow-up command/resolve per the Interactive Forms spec.
            params = currentParams.copy(formFields = null, formAnswers = answers),
        )
        if (resolveResult.cancelled || isDisposed || project.isDisposed) return
        val nextResolved = resolveResult.params
        if (nextResolved == null) {
            activeDialogError = DartBundle.message("dart.refactoring.lsp.no.response")
            updateErrorInfo(doValidateAll())
            return
        }
        applyFollowUpResolveResponse(nextResolved, previousFields, previousRawValues, previousKindById)
    }

    private fun applyFollowUpResolveResponse(
        nextResolved: InteractiveExecuteCommandParams,
        previousFields: List<FormField>,
        previousRawValues: Map<String, Any?>,
        previousKindById: Map<String, String>,
    ) {
        val nextFields = nextResolved.formFields
        if (nextFields.isNullOrEmpty()) {
            finalResolvedParams = nextResolved
            super.doOKAction()
            return
        }

        currentParams = nextResolved
        fields = nextFields
        populateServerErrors(nextFields)
        if (!hasSameFormStructure(previousFields, nextFields)) {
            rebuildFormPanel(
                serverAnswersById = nonNullServerAnswers(nextResolved),
                previousRawValues = previousRawValues,
                previousKindById = previousKindById,
            )
            if (isShowing) {
                pack()
                focusTargets.values.firstOrNull()?.requestFocusInWindow()
            }
        }
        updateErrorInfo(doValidateAll())
    }

    companion object {
        private fun fieldLabel(description: String): String =
            if (description.endsWith(":")) description else "$description:"

        private fun nonNullServerAnswers(params: InteractiveExecuteCommandParams): Map<String, Any> =
            params.formAnswers.orEmpty().mapNotNull { answer -> answer.value?.let { answer.id to it } }.toMap()

        private fun hasSameFormStructure(oldFields: List<FormField>, newFields: List<FormField>): Boolean {
            if (oldFields.size != newFields.size) return false
            return oldFields.zip(newFields).all { (old, new) ->
                old.id == new.id &&
                    old.description == new.description &&
                    old.type == new.type &&
                    old.required == new.required
            }
        }
    }
}
