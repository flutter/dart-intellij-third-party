/*
 * Copyright 2026 The Chromium Authors. All rights reserved.
 * Use of this source code is governed by a BSD-style license that can be
 * found in the LICENSE file.
 */
package com.jetbrains.lang.dart.lsp

import com.intellij.openapi.ui.ValidationInfo
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.util.io.OSAgnosticPathUtil
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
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
        val parsed = runCatching { URI(uriString) }.getOrNull()
        if (parsed != null) {
            if (!parsed.scheme.equals("file", ignoreCase = true)) {
                return uriString
            }
            // Paths.get(URI) rejects valid file: URIs with authorities (e.g. partial typing "file://a"),
            // queries, fragments, or opaque paths; fall back rather than throwing on the EDT.
            runCatching { Paths.get(parsed).toString() }.getOrNull()?.let {
                return FileUtil.toSystemDependentName(it)
            }
        }
        if (uriString.startsWith("file://", ignoreCase = true)) {
            val raw = uriString.substring("file://".length)
            val path = if (raw.length >= 3 && raw[0] == '/' && OSAgnosticPathUtil.startsWithWindowsDrive(raw.substring(1))) {
                raw.substring(1)
            } else {
                raw
            }
            return FileUtil.toSystemDependentName(path)
        }
        return uriString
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
        return FileUtil.toCanonicalPath(resolvedFile.path)
    }

    fun filePathToUriString(filePath: String, basePath: String? = null): String {
        val trimmed = filePath.trim()
        if (trimmed.isEmpty()) return ""
        if (trimmed.startsWith("file://", ignoreCase = true)) {
            val parsed = runCatching { URI(trimmed) }.getOrNull()
            if (parsed != null && parsed.scheme.equals("file", ignoreCase = true)) {
                return DartLspServerDescriptor.normalizeWindowsDriveInFileUri(trimmed)
            }
        }
        val normalizedPath = resolveLocalFilePath(trimmed, basePath)
        return DartLspServerDescriptor.filePathToFileUri(normalizedPath)
    }

    fun parseNumberAnswer(text: String): Number? {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return null
        trimmed.toLongOrNull()?.let { return it }
        val last = trimmed.last()
        if (last == 'f' || last == 'F' || last == 'd' || last == 'D') return null
        if (trimmed.contains('x', ignoreCase = true)) return null
        return trimmed.toDoubleOrNull()?.takeIf { it.isFinite() }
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
            FormFieldType.KIND_STRING -> validateStringField(field, rawValue, component)
            FormFieldType.KIND_NUMBER -> validateNumberField(field, rawValue, component)
            FormFieldType.KIND_FILE -> validateFileField(field, rawValue, component, basePath)
            else -> null
        }
    }

    private fun validateRequired(field: FormField, component: JComponent?): ValidationInfo? =
        if (field.required) {
            ValidationInfo(DartBundle.message("dart.refactoring.interactive.form.required"), component)
        } else {
            null
        }

    private fun validateStringField(field: FormField, rawValue: Any?, component: JComponent?): ValidationInfo? {
        val text = (rawValue as? String).orEmpty()
        if (text.isEmpty()) return validateRequired(field, component)

        var highestNonErrorSeverity = 0
        var highestNonErrorValidation: ValidationInfo? = null
        for (validator in field.type.validators.orEmpty()) {
            if (validator.kind != RegexValidator.KIND_REGEX) continue
            val pattern = validator.pattern ?: continue
            val regex = getCompiledRegex(pattern) ?: continue
            if (regex.containsMatchIn(text) != validator.matchIsValid) {
                if (validator.severity >= RegexValidator.SEVERITY_ERROR) {
                    return ValidationInfo(validator.message, component)
                } else if (validator.severity > highestNonErrorSeverity) {
                    highestNonErrorSeverity = validator.severity
                    highestNonErrorValidation = ValidationInfo(validator.message, component).asWarning().withOKEnabled()
                }
            }
        }
        return highestNonErrorValidation
    }

    private fun validateNumberField(field: FormField, rawValue: Any?, component: JComponent?): ValidationInfo? {
        val text = (rawValue as? String)?.trim().orEmpty()
        if (text.isEmpty()) return validateRequired(field, component)
        if (parseNumberAnswer(text) == null) {
            return ValidationInfo(DartBundle.message("dart.refactoring.interactive.form.invalid.number"), component)
        }
        return null
    }

    private fun validateFileField(
        field: FormField,
        rawValue: Any?,
        component: JComponent?,
        basePath: String?,
    ): ValidationInfo? {
        val pathText = (rawValue as? String)?.trim().orEmpty()
        if (pathText.isEmpty()) return validateRequired(field, component)

        val resolvedPath = resolveLocalFilePath(pathText, basePath)
        // LocalFileSystem.findFileByPath reads only the in-memory VFS cache (no disk refresh), so it stays EDT-safe.
        val vFile = LocalFileSystem.getInstance().findFileByPath(resolvedPath)?.takeIf { it.isValid }
        validateFileExistence(field.type.existence, vFile != null, component)?.let { return it }
        validateFileType(field.type.type, vFile, component)?.let { return it }

        val fileType = field.type.type
        val allowsRegular = fileType == null || (fileType and FormFieldType.FILE_TYPE_REGULAR) != 0
        val allowsDirectory = fileType != null && (fileType and FormFieldType.FILE_TYPE_DIRECTORY) != 0
        val isDirectoryTarget = vFile?.isDirectory == true || (allowsDirectory && !allowsRegular)
        return if (isDirectoryTarget) null else validateFileExtension(field.type.filters, resolvedPath, component)
    }

    private fun validateFileExtension(
        rawFilters: List<String>?,
        resolvedPath: String,
        component: JComponent?,
    ): ValidationInfo? {
        val filters = rawFilters?.filter { it.isNotBlank() }.orEmpty()
        if (filters.isEmpty()) return null
        val ext = File(resolvedPath).name.substringAfterLast('.', "")
        if (filters.none { it.equals(ext, ignoreCase = true) }) {
            return ValidationInfo(
                DartBundle.message("dart.refactoring.interactive.form.invalid.file.extension", filters.joinToString(", ") { ".$it" }),
                component,
            )
        }
        return null
    }

    private fun validateFileExistence(
        existence: Int?,
        exists: Boolean,
        component: JComponent?,
    ): ValidationInfo? {
        if (existence == null) return null
        val allowsNew = (existence and FormFieldType.FILE_EXISTENCE_NEW) != 0
        val allowsExisting = (existence and FormFieldType.FILE_EXISTENCE_EXISTING) != 0
        if (!allowsNew && allowsExisting && !exists) {
            return ValidationInfo(DartBundle.message("dart.refactoring.interactive.form.file.not.found"), component)
        }
        if (allowsNew && !allowsExisting && exists) {
            return ValidationInfo(DartBundle.message("dart.refactoring.interactive.form.file.already.exists"), component)
        }
        return null
    }

    private fun validateFileType(
        fileType: Int?,
        vFile: VirtualFile?,
        component: JComponent?,
    ): ValidationInfo? {
        if (fileType == null || vFile == null) return null
        val allowsRegular = (fileType and FormFieldType.FILE_TYPE_REGULAR) != 0
        val allowsDirectory = (fileType and FormFieldType.FILE_TYPE_DIRECTORY) != 0
        if (allowsRegular && !allowsDirectory && vFile.isDirectory) {
            return ValidationInfo(DartBundle.message("dart.refactoring.interactive.form.expected.regular.file"), component)
        }
        if (allowsDirectory && !allowsRegular && !vFile.isDirectory) {
            return ValidationInfo(DartBundle.message("dart.refactoring.interactive.form.expected.directory"), component)
        }
        return null
    }

    /**
     * Builds the list of [FormAnswer]s to submit in a follow-up `command/resolve` call.
     *
     * Optional fields left blank are omitted so the analysis server treats them as unanswered.
     */
    fun collectFormAnswers(
        fields: List<FormField>,
        rawValuesById: Map<String, Any?>,
        basePath: String? = null,
    ): List<FormAnswer> = fields.mapNotNull { field ->
        collectFieldAnswer(field, rawValuesById[field.id], basePath)
    }

    private fun collectFieldAnswer(field: FormField, rawValue: Any?, basePath: String?): FormAnswer? =
        when (field.type.kind) {
            FormFieldType.KIND_BOOL -> {
                val boolVal = rawValue as? Boolean ?: (field.defaultValue as? Boolean) ?: false
                FormAnswer(field.id, boolVal)
            }
            FormFieldType.KIND_NUMBER -> {
                val text = (rawValue as? String)?.trim().orEmpty()
                parseNumberAnswer(text)?.let { FormAnswer(field.id, it) }
            }
            FormFieldType.KIND_FILE -> {
                val pathText = (rawValue as? String)?.trim().orEmpty()
                if (pathText.isNotEmpty() || field.required) {
                    FormAnswer(field.id, filePathToUriString(pathText, basePath))
                } else {
                    null
                }
            }
            else -> {
                val text = (rawValue as? String).orEmpty()
                if (text.isNotEmpty() || field.required) FormAnswer(field.id, text) else null
            }
        }
}
