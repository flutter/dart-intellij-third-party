/*
 * Copyright 2026 The Chromium Authors. All rights reserved.
 * Use of this source code is governed by a BSD-style license that can be
 * found in the LICENSE file.
 */
package com.jetbrains.lang.dart.lsp

import com.intellij.openapi.ui.ValidationInfo
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.LocalFileSystem
import com.jetbrains.lang.dart.DartBundle
import java.io.File
import java.net.URI
import java.nio.file.Paths
import java.util.concurrent.ConcurrentHashMap
import javax.swing.JComponent

/**
 * Pure client-side validation, URI/path conversion, number formatting, and [FormAnswer]
 * collection helpers for Dart LSP interactive forms (`command/resolve`).
 */
internal object DartInteractiveFormValidator {
    private val regexCache = ConcurrentHashMap<String, Result<Regex>>()

    fun getCompiledRegex(pattern: String): Regex? {
        return regexCache.computeIfAbsent(pattern) { pat ->
            runCatching { Regex(pat) }
        }.getOrNull()
    }

    fun uriStringToFilePath(uriString: String?): String {
        if (uriString.isNullOrBlank()) return ""
        return try {
            val uri = URI(uriString)
            if ("file".equals(uri.scheme, ignoreCase = true)) {
                FileUtil.toSystemDependentName(Paths.get(uri).toString())
            } else {
                uriString
            }
        } catch (_: Exception) {
            uriString
        }
    }

    fun resolveLocalFilePath(pathOrUri: String, basePath: String? = null): String {
        val trimmed = pathOrUri.trim()
        if (trimmed.isEmpty()) return ""
        val localPath = if (trimmed.startsWith("file://", ignoreCase = true)) {
            uriStringToFilePath(trimmed)
        } else {
            trimmed
        }
        val normalized = FileUtil.toSystemIndependentName(localPath)
        val file = File(normalized)
        val resolvedFile = if (!file.isAbsolute && !basePath.isNullOrBlank()) {
            File(FileUtil.toSystemIndependentName(basePath), normalized)
        } else {
            file
        }
        return FileUtil.toSystemIndependentName(resolvedFile.path)
    }

    fun filePathToUriString(filePath: String, basePath: String? = null): String {
        val trimmed = filePath.trim()
        if (trimmed.isEmpty()) return ""
        if (trimmed.startsWith("file://", ignoreCase = true)) {
            return DartLspServerDescriptor.normalizeWindowsDriveInFileUri(trimmed)
        }
        val normalizedPath = resolveLocalFilePath(trimmed, basePath)
        return DartLspServerDescriptor.filePathToFileUri(normalizedPath)
    }

    fun parseNumberAnswer(text: String): Number? {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return null
        return trimmed.toLongOrNull() ?: trimmed.toDoubleOrNull()?.takeIf { it.isFinite() }
    }

    fun formatNumberDefault(value: Any?): String = when (value) {
        is Double -> {
            if (value.isFinite() &&
                value >= Long.MIN_VALUE.toDouble() &&
                value < Long.MAX_VALUE.toDouble() &&
                value == value.toLong().toDouble()
            ) {
                value.toLong().toString()
            } else {
                value.toString()
            }
        }
        is Number -> value.toString()
        is String -> value
        else -> ""
    }

    /**
     * Validates a single [FormField] against client-side rules and any active server-side error.
     *
     * Returns a [ValidationInfo] if invalid or if a warning should be displayed, or `null` if valid.
     */
    fun validateFieldInput(
        field: FormField,
        rawValue: Any?,
        activeServerError: String? = field.error,
        component: JComponent? = null,
        basePath: String? = null,
    ): ValidationInfo? {
        if (!activeServerError.isNullOrBlank()) {
            return ValidationInfo(activeServerError, component)
        }

        return when (field.type.kind) {
            FormFieldType.KIND_BOOL -> null

            FormFieldType.KIND_STRING -> {
                val text = (rawValue as? String).orEmpty()
                if (text.isEmpty()) {
                    if (field.required) {
                        return ValidationInfo(DartBundle.message("dart.refactoring.interactive.form.required"), component)
                    }
                    return null
                }
                var highestNonErrorSeverity = 0
                var highestNonErrorValidation: ValidationInfo? = null
                for (validator in field.type.validators.orEmpty()) {
                    if (validator.kind != "regex") continue
                    val regex = getCompiledRegex(validator.pattern) ?: continue
                    val matches = regex.containsMatchIn(text)
                    if (matches != validator.matchIsValid) {
                        if (validator.severity >= RegexValidator.SEVERITY_ERROR) {
                            return ValidationInfo(validator.message, component)
                        } else if (validator.severity > highestNonErrorSeverity) {
                            highestNonErrorSeverity = validator.severity
                            highestNonErrorValidation = ValidationInfo(validator.message, component).asWarning().withOKEnabled()
                        }
                    }
                }
                highestNonErrorValidation
            }

            FormFieldType.KIND_NUMBER -> {
                val text = (rawValue as? String)?.trim().orEmpty()
                if (text.isEmpty()) {
                    if (field.required) {
                        return ValidationInfo(DartBundle.message("dart.refactoring.interactive.form.required"), component)
                    }
                    return null
                }
                if (parseNumberAnswer(text) == null) {
                    return ValidationInfo(DartBundle.message("dart.refactoring.interactive.form.invalid.number"), component)
                }
                null
            }

            FormFieldType.KIND_FILE -> {
                val pathText = (rawValue as? String)?.trim().orEmpty()
                if (pathText.isEmpty()) {
                    if (field.required) {
                        return ValidationInfo(DartBundle.message("dart.refactoring.interactive.form.required"), component)
                    }
                    return null
                }
                val resolvedPath = resolveLocalFilePath(pathText, basePath)
                val filters = field.type.filters?.filter { it.isNotBlank() }.orEmpty()
                if (filters.isNotEmpty()) {
                    val fileName = File(resolvedPath).name
                    val ext = fileName.substringAfterLast('.', "")
                    if (filters.none { it.equals(ext, ignoreCase = true) }) {
                        return ValidationInfo(
                            DartBundle.message("dart.refactoring.interactive.form.invalid.file.extension", filters.joinToString(", ") { ".$it" }),
                            component,
                        )
                    }
                }
                val existence = field.type.existence
                val fileType = field.type.type
                if (existence != null || fileType != null) {
                    val vFile = LocalFileSystem.getInstance().findFileByPath(resolvedPath)
                    val exists = vFile != null && vFile.isValid
                    if (existence != null) {
                        val allowsNew = (existence and FormFieldType.FILE_EXISTENCE_NEW) != 0
                        val allowsExisting = (existence and FormFieldType.FILE_EXISTENCE_EXISTING) != 0
                        if (!allowsNew && allowsExisting && !exists) {
                            return ValidationInfo(DartBundle.message("dart.refactoring.interactive.form.file.not.found"), component)
                        }
                        if (allowsNew && !allowsExisting && exists) {
                            return ValidationInfo(DartBundle.message("dart.refactoring.interactive.form.file.already.exists"), component)
                        }
                    }
                    if (exists && fileType != null) {
                        val allowsRegular = (fileType and FormFieldType.FILE_TYPE_REGULAR) != 0
                        val allowsDirectory = (fileType and FormFieldType.FILE_TYPE_DIRECTORY) != 0
                        if (allowsRegular && !allowsDirectory && vFile.isDirectory) {
                            return ValidationInfo(DartBundle.message("dart.refactoring.interactive.form.expected.regular.file"), component)
                        }
                        if (allowsDirectory && !allowsRegular && !vFile.isDirectory) {
                            return ValidationInfo(DartBundle.message("dart.refactoring.interactive.form.expected.directory"), component)
                        }
                    }
                }
                null
            }

            else -> null
        }
    }

    /**
     * Builds the list of [FormAnswer]s to submit in a follow-up `command/resolve` call.
     *
     * Optional fields with blank values are omitted because `FormAnswer.value` is non-nullable
     * in the Dart Analysis Server's generated protocol (`protocol_custom_generated.dart`).
     */
    fun collectFormAnswers(
        fields: List<FormField>,
        rawValuesById: Map<String, Any?>,
        basePath: String? = null,
    ): List<FormAnswer> {
        val answers = mutableListOf<FormAnswer>()
        for (field in fields) {
            val rawValue = rawValuesById[field.id]
            when (field.type.kind) {
                FormFieldType.KIND_BOOL -> {
                    val boolVal = rawValue as? Boolean ?: (field.defaultValue as? Boolean) ?: false
                    answers.add(FormAnswer(field.id, boolVal))
                }
                FormFieldType.KIND_NUMBER -> {
                    val text = (rawValue as? String)?.trim().orEmpty()
                    if (text.isNotEmpty()) {
                        val number = parseNumberAnswer(text) ?: continue
                        answers.add(FormAnswer(field.id, number))
                    }
                }
                FormFieldType.KIND_FILE -> {
                    val pathText = (rawValue as? String)?.trim().orEmpty()
                    if (pathText.isNotEmpty() || field.required) {
                        answers.add(FormAnswer(field.id, filePathToUriString(pathText, basePath)))
                    }
                }
                else -> {
                    val text = (rawValue as? String).orEmpty()
                    if (text.isNotEmpty() || field.required) {
                        answers.add(FormAnswer(field.id, text))
                    }
                }
            }
        }
        return answers
    }
}
