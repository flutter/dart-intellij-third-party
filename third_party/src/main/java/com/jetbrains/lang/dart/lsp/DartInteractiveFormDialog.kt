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
class DartInteractiveFormDialog(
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
    internal val activeServerErrors: MutableMap<String, String?> = mutableMapOf()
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
            if (!field.error.isNullOrBlank()) {
                activeServerErrors[field.id] = field.error
            }
        }
    }

    public override fun createCenterPanel(): JComponent {
        val serverAnswersById = currentParams.formAnswers.orEmpty().associate { it.id to it.value }
        rebuildFormPanel(
            serverAnswersById = serverAnswersById,
            previousRawValues = emptyMap(),
            previousKindById = emptyMap(),
        )
        return formContainer
    }

    private fun rebuildFormPanel(
        serverAnswersById: Map<String, Any?>,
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
            FormFieldType.KIND_BOOL -> {
                val defaultBool = initialValue as? Boolean ?: false
                val checkBox = JBCheckBox(field.description, defaultBool)
                checkBox.addActionListener {
                    activeServerErrors.remove(field.id)
                }
                fieldComponents[field.id] = checkBox
                focusTargets[field.id] = checkBox
                builder.addComponent(checkBox)
            }

            FormFieldType.KIND_FILE -> {
                val initialPath = if (isRawUiValue) {
                    (initialValue as? String).orEmpty()
                } else {
                    DartInteractiveFormValidator.uriStringToFilePath(initialValue as? String)
                }
                val fileTypeFlags = field.type.type ?: FormFieldType.FILE_TYPE_REGULAR
                val chooseFiles = (fileTypeFlags and FormFieldType.FILE_TYPE_REGULAR) != 0
                val chooseFolders = (fileTypeFlags and FormFieldType.FILE_TYPE_DIRECTORY) != 0
                val descriptor = FileChooserDescriptor(chooseFiles, chooseFolders, false, false, false, false)
                    .withTitle(field.description)
                val filters = field.type.filters?.filter { it.isNotBlank() }.orEmpty()
                if (filters.isNotEmpty() && chooseFiles && !chooseFolders) {
                    val filterDescription = filters.joinToString(", ") { ".$it" }
                    descriptor.withExtensionFilter(
                        filterDescription,
                        *filters.toTypedArray(),
                    )
                }
                val browseField = TextFieldWithBrowseButton()
                Disposer.register(parentDisposable, browseField)
                browseField.text = initialPath
                browseField.addBrowseFolderListener(project, descriptor)
                browseField.textField.document.addDocumentListener(object : DocumentAdapter() {
                    override fun textChanged(e: DocumentEvent) {
                        activeServerErrors.remove(field.id)
                    }
                })
                fieldComponents[field.id] = browseField
                focusTargets[field.id] = browseField.textField
                builder.addLabeledComponent("${field.description}:", browseField)
            }

            FormFieldType.KIND_NUMBER -> {
                val defaultNumberText = if (isRawUiValue) {
                    (initialValue as? String).orEmpty()
                } else {
                    DartInteractiveFormValidator.formatNumberDefault(initialValue)
                }
                val textField = JBTextField(defaultNumberText, 25)
                textField.document.addDocumentListener(object : DocumentAdapter() {
                    override fun textChanged(e: DocumentEvent) {
                        activeServerErrors.remove(field.id)
                    }
                })
                fieldComponents[field.id] = textField
                focusTargets[field.id] = textField
                builder.addLabeledComponent("${field.description}:", textField)
            }

            else -> {
                val defaultText = initialValue?.toString().orEmpty()
                val textField = JBTextField(defaultText, 25)
                textField.document.addDocumentListener(object : DocumentAdapter() {
                    override fun textChanged(e: DocumentEvent) {
                        activeServerErrors.remove(field.id)
                    }
                })
                fieldComponents[field.id] = textField
                focusTargets[field.id] = textField
                builder.addLabeledComponent("${field.description}:", textField)
            }
        }
    }

    public override fun getPreferredFocusedComponent(): JComponent? {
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
        return results
    }

    public override fun doOKAction() {
        val blockingErrors = doValidateAll().filter { !it.warning }
        if (blockingErrors.isNotEmpty()) {
            updateErrorInfo(blockingErrors)
            return
        }

        setErrorText(null)
        val previousFields = fields
        val previousRawValues = collectRawValues()
        val previousKindById = previousFields.associate { it.id to it.type.kind }
        val answers = DartInteractiveFormValidator.collectFormAnswers(previousFields, previousRawValues, project.basePath)
        val requestParams = currentParams.copy(formAnswers = answers)
        val resolveResult = resolveCommandWithProgress(
            project = project,
            server = server,
            progressTitle = dialogTitle,
            params = requestParams,
        )
        if (resolveResult.cancelled) {
            return
        }
        val nextResolved = resolveResult.params
        if (nextResolved == null) {
            setErrorText(DartBundle.message("dart.refactoring.lsp.no.response"))
            return
        }

        if (nextResolved.formFields.isNullOrEmpty()) {
            finalResolvedParams = nextResolved
            super.doOKAction()
            return
        }

        currentParams = nextResolved
        fields = nextResolved.formFields
        populateServerErrors(nextResolved.formFields)
        if (!hasSameFormStructure(previousFields, nextResolved.formFields)) {
            val serverAnswersById = nextResolved.formAnswers.orEmpty().associate { it.id to it.value }
            rebuildFormPanel(
                serverAnswersById = serverAnswersById,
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
