/*
 * Copyright 2026 The Chromium Authors. All rights reserved.
 * Use of this source code is governed by a BSD-style license that can be
 * found in the LICENSE file.
 */
package com.jetbrains.lang.dart.lsp

import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.LocalFileSystem
import com.jetbrains.lang.dart.DartBundle
import com.jetbrains.lang.dart.DartCodeInsightFixtureTestCase
import java.nio.file.Files

class DartInteractiveFormValidatorTest : DartCodeInsightFixtureTestCase() {

    fun testRegexCacheReusesCompiledInstancesAndHandlesMalformedPatterns() {
        val validRegex1 = DartInteractiveFormValidator.getCompiledRegex("^[a-z]+$")
        val validRegex2 = DartInteractiveFormValidator.getCompiledRegex("^[a-z]+$")
        assertNotNull(validRegex1)
        assertSame("regexCache must return the same compiled Regex instance", validRegex1, validRegex2)
        assertNull("Malformed regex pattern must return null without throwing", DartInteractiveFormValidator.getCompiledRegex("[unclosed"))
        assertNull("Cached malformed regex pattern must continue returning null", DartInteractiveFormValidator.getCompiledRegex("[unclosed"))
    }

    fun testFormatNumberDefaultAvoidsLargeDoubleTruncation() {
        assertEquals("3", DartInteractiveFormValidator.formatNumberDefault(3L))
        assertEquals("3", DartInteractiveFormValidator.formatNumberDefault(3.0))
        assertEquals("3.5", DartInteractiveFormValidator.formatNumberDefault(3.5))
        assertEquals("9.223372036854776E18", DartInteractiveFormValidator.formatNumberDefault(9223372036854775808.0))
    }

    private fun createIdentifierStringField(): FormField = FormField(
        id = "name",
        description = "Method name",
        required = true,
        defaultValue = "newMethod",
        type = FormFieldType(
            kind = FormFieldType.KIND_STRING,
            validators = listOf(
                RegexValidator(
                    kind = "future_custom",
                    pattern = null,
                    matchIsValid = true,
                    message = "Unsupported validator must be ignored.",
                    severity = RegexValidator.SEVERITY_ERROR,
                ),
                RegexValidator(
                    pattern = "^[a-zA-Z_${'$'}][a-zA-Z0-9_${'$'}]*${'$'}",
                    matchIsValid = true,
                    message = "Method name must be a valid identifier.",
                    severity = RegexValidator.SEVERITY_ERROR,
                ),
                RegexValidator(
                    pattern = "^(await|yield|class)${'$'}",
                    matchIsValid = false,
                    message = "Method name must not be a reserved keyword.",
                    severity = RegexValidator.SEVERITY_ERROR,
                ),
                RegexValidator(
                    pattern = "^.{3,}",
                    matchIsValid = true,
                    message = "Name is very short.",
                    severity = RegexValidator.SEVERITY_INFO,
                ),
                RegexValidator(
                    pattern = "^_*[a-z][a-zA-Z0-9_${'$'}]*${'$'}",
                    matchIsValid = true,
                    message = "Name should start with a lowercase letter.",
                    severity = RegexValidator.SEVERITY_WARNING,
                ),
            ),
        ),
    )

    fun testStringFieldRegexSeverityPrecedenceAndUnknownValidator() {
        val stringField = createIdentifierStringField()

        // Valid lowerCamelCase identifier passes (unknown validator with null pattern is ignored).
        assertNull(DartInteractiveFormValidator.validateFieldInput(stringField, "myHelper"))

        // Empty required field produces a blocking error.
        val emptyValidation = requireNotNull(DartInteractiveFormValidator.validateFieldInput(stringField, ""))
        assertFalse(emptyValidation.warning)

        // Invalid identifier (starts with digit) triggers SEVERITY_ERROR.
        val invalidIdValidation = requireNotNull(DartInteractiveFormValidator.validateFieldInput(stringField, "123bad"))
        assertFalse("SEVERITY_ERROR must produce blocking ValidationInfo", invalidIdValidation.warning)
        assertEquals("Method name must be a valid identifier.", invalidIdValidation.message)

        // Reserved keyword (matchIsValid = false) triggers SEVERITY_ERROR.
        val keywordValidation = requireNotNull(DartInteractiveFormValidator.validateFieldInput(stringField, "class"))
        assertFalse(keywordValidation.warning)
        assertEquals("Method name must not be a reserved keyword.", keywordValidation.message)

        // "Ab" fails both INFO (<3 chars) and WARNING (uppercase); WARNING takes precedence over INFO.
        val warningValidation = requireNotNull(DartInteractiveFormValidator.validateFieldInput(stringField, "Ab"))
        assertTrue("SEVERITY_WARNING must produce warning ValidationInfo", warningValidation.warning)
        assertTrue("Warning ValidationInfo must keep OK enabled", warningValidation.okEnabled)
        assertEquals("Name should start with a lowercase letter.", warningValidation.message)

        // Active server-side error takes precedence over client-side rules until cleared.
        val serverErrValidation = requireNotNull(
            DartInteractiveFormValidator.validateFieldInput(
                stringField,
                "myHelper",
                activeServerError = "A method with name 'myHelper' already exists.",
            ),
        )
        assertFalse(serverErrValidation.warning)
        assertEquals("A method with name 'myHelper' already exists.", serverErrValidation.message)
    }

    fun testNumberFieldValidationAndParsing() {
        val numberField = FormField(
            id = "count",
            description = "Count",
            required = true,
            type = FormFieldType(kind = FormFieldType.KIND_NUMBER),
        )
        assertNull(DartInteractiveFormValidator.validateFieldInput(numberField, "42"))
        assertNull(DartInteractiveFormValidator.validateFieldInput(numberField, "3.14"))
        val badNumber = requireNotNull(DartInteractiveFormValidator.validateFieldInput(numberField, "notANumber"))
        assertFalse(badNumber.warning)
        assertNotNull("NaN must be rejected", DartInteractiveFormValidator.validateFieldInput(numberField, "NaN"))
        assertNotNull("Infinity must be rejected", DartInteractiveFormValidator.validateFieldInput(numberField, "Infinity"))
        assertNotNull("-Infinity must be rejected", DartInteractiveFormValidator.validateFieldInput(numberField, "-Infinity"))
        assertEquals(42L, DartInteractiveFormValidator.parseNumberAnswer("42"))
        assertEquals(3.14, DartInteractiveFormValidator.parseNumberAnswer("3.14"))
        assertNull(DartInteractiveFormValidator.parseNumberAnswer("NaN"))
        assertNull(DartInteractiveFormValidator.parseNumberAnswer("Infinity"))
        assertNull("Java double suffix must be rejected", DartInteractiveFormValidator.parseNumberAnswer("12d"))
        assertNull("Java float suffix must be rejected", DartInteractiveFormValidator.parseNumberAnswer("5f"))
        assertNull("Hex float literal must be rejected", DartInteractiveFormValidator.parseNumberAnswer("0x1.0p0"))
    }

    fun testFileFieldExtensionExistenceTypeAndUriRoundTrip() {
        val fileField = FormField(
            id = "file",
            description = "Destination file",
            required = true,
            type = FormFieldType(
                kind = FormFieldType.KIND_FILE,
                filters = listOf("dart"),
            ),
        )
        assertNull(DartInteractiveFormValidator.validateFieldInput(fileField, "/tmp/moved_widget.dart"))
        val badExt = requireNotNull(DartInteractiveFormValidator.validateFieldInput(fileField, "/tmp/moved_widget.txt"))
        assertFalse(badExt.warning)
        assertTrue(badExt.message.contains(".dart"))

        val tempDir = Files.createTempDirectory("dart_interactive_form_test")
        try {
            val existingFile = Files.createFile(tempDir.resolve("existing.dart"))
            val existingSubDir = Files.createDirectory(tempDir.resolve("subdir"))
            val missingFile = tempDir.resolve("new_nonexistent_file.dart")
            val localFs = LocalFileSystem.getInstance()
            assertNotNull(localFs.refreshAndFindFileByNioFile(existingFile))
            assertNotNull(localFs.refreshAndFindFileByNioFile(existingSubDir))

            val tempDirPath = FileUtil.toSystemIndependentName(tempDir.toString())
            val uriStr = DartInteractiveFormValidator.filePathToUriString("new_nonexistent_file.dart", tempDirPath)
            assertTrue("Expected file:// URI, got: $uriStr", uriStr.startsWith("file:///"))
            val roundTripPath = DartInteractiveFormValidator.uriStringToFilePath(uriStr)
            assertFalse("URI round-trip must decode to local path, not fallback URI: $roundTripPath", roundTripPath.startsWith("file://"))
            assertEquals(
                FileUtil.toSystemIndependentName(missingFile.toString()),
                FileUtil.toSystemIndependentName(roundTripPath),
            )

            val newOnlyField = fileField.copy(
                type = FormFieldType(kind = FormFieldType.KIND_FILE, existence = FormFieldType.FILE_EXISTENCE_NEW),
            )
            assertNull(DartInteractiveFormValidator.validateFieldInput(newOnlyField, missingFile.toString()))
            val alreadyExistsErr = requireNotNull(DartInteractiveFormValidator.validateFieldInput(newOnlyField, existingFile.toString()))
            assertFalse(alreadyExistsErr.warning)
            assertEquals(DartBundle.message("dart.refactoring.interactive.form.file.already.exists"), alreadyExistsErr.message)

            val existingOnlyField = fileField.copy(
                type = FormFieldType(kind = FormFieldType.KIND_FILE, existence = FormFieldType.FILE_EXISTENCE_EXISTING),
            )
            assertNull(DartInteractiveFormValidator.validateFieldInput(existingOnlyField, existingFile.toString()))
            val notFoundErr = requireNotNull(DartInteractiveFormValidator.validateFieldInput(existingOnlyField, missingFile.toString()))
            assertFalse(notFoundErr.warning)
            assertEquals(DartBundle.message("dart.refactoring.interactive.form.file.not.found"), notFoundErr.message)

            val newOrExistingField = fileField.copy(
                type = FormFieldType(
                    kind = FormFieldType.KIND_FILE,
                    existence = FormFieldType.FILE_EXISTENCE_NEW or FormFieldType.FILE_EXISTENCE_EXISTING,
                ),
            )
            assertNull(DartInteractiveFormValidator.validateFieldInput(newOrExistingField, missingFile.toString()))
            assertNull(DartInteractiveFormValidator.validateFieldInput(newOrExistingField, existingFile.toString()))

            val regularOnlyField = fileField.copy(
                type = FormFieldType(kind = FormFieldType.KIND_FILE, type = FormFieldType.FILE_TYPE_REGULAR),
            )
            assertNull(DartInteractiveFormValidator.validateFieldInput(regularOnlyField, existingFile.toString()))
            val expectedFileErr = requireNotNull(DartInteractiveFormValidator.validateFieldInput(regularOnlyField, existingSubDir.toString()))
            assertFalse(expectedFileErr.warning)
            assertEquals(DartBundle.message("dart.refactoring.interactive.form.expected.regular.file"), expectedFileErr.message)

            val dirOnlyField = fileField.copy(
                type = FormFieldType(kind = FormFieldType.KIND_FILE, type = FormFieldType.FILE_TYPE_DIRECTORY),
            )
            assertNull(DartInteractiveFormValidator.validateFieldInput(dirOnlyField, existingSubDir.toString()))
            val expectedDirErr = requireNotNull(DartInteractiveFormValidator.validateFieldInput(dirOnlyField, existingFile.toString()))
            assertFalse(expectedDirErr.warning)
            assertEquals(DartBundle.message("dart.refactoring.interactive.form.expected.directory"), expectedDirErr.message)

            // Relative paths with `.` / `..` must canonicalize so VFS lookups and URIs match existing files.
            assertNull(
                "Dot-relative existing path must resolve in VFS",
                DartInteractiveFormValidator.validateFieldInput(existingOnlyField, "./existing.dart", basePath = tempDirPath),
            )
            assertNull(
                "Parent-relative existing path must resolve in VFS",
                DartInteractiveFormValidator.validateFieldInput(existingOnlyField, "subdir/../existing.dart", basePath = tempDirPath),
            )
            val canonicalUri = DartInteractiveFormValidator.filePathToUriString("subdir/../existing.dart", tempDirPath)
            assertFalse("Canonicalized URI must not contain '..': $canonicalUri", canonicalUri.contains(".."))

            // Directory targets must not be rejected by file extension filters when directories are allowed.
            val fileOrDirWithFilter = fileField.copy(
                type = FormFieldType(
                    kind = FormFieldType.KIND_FILE,
                    type = FormFieldType.FILE_TYPE_REGULAR or FormFieldType.FILE_TYPE_DIRECTORY,
                    filters = listOf("dart"),
                ),
            )
            assertNull(DartInteractiveFormValidator.validateFieldInput(fileOrDirWithFilter, existingSubDir.toString()))
            assertNull(DartInteractiveFormValidator.validateFieldInput(fileOrDirWithFilter, existingFile.toString()))
            assertNotNull(DartInteractiveFormValidator.validateFieldInput(fileOrDirWithFilter, "/tmp/bad.txt"))
        } finally {
            FileUtil.delete(tempDir.toFile())
        }
    }

    fun testWindowsDriveAndUnencodedSpaceFileUriNormalization() {
        assertEquals("file:///C:/proj/main.dart", DartInteractiveFormValidator.filePathToUriString("FILE:///c:/proj/main.dart"))
        assertEquals("file:///C%3A/proj/main.dart", DartInteractiveFormValidator.filePathToUriString("file:///c%3a/proj/main.dart"))
        assertEquals("file:///tmp/my%20file.dart", DartInteractiveFormValidator.filePathToUriString("file:///tmp/my file.dart"))
        assertEquals("/tmp/my file.dart", FileUtil.toSystemIndependentName(DartInteractiveFormValidator.resolveLocalFilePath("file:///tmp/my file.dart", "/ignored")))

        // Transient or non-standard file: URIs rejected by Paths.get(URI) must not throw during EDT validation.
        val fileField = FormField(
            id = "file",
            description = "Destination file",
            type = FormFieldType(kind = FormFieldType.KIND_FILE, filters = listOf("dart")),
            required = true,
        )
        for (edgeUri in listOf("file://a", "file://tmp/foo.dart", "file:///tmp/foo.dart#L1", "file:///tmp/foo.dart?q=1", "file:foo.dart")) {
            assertTrue(DartInteractiveFormValidator.uriStringToFilePath(edgeUri).isNotEmpty())
            DartInteractiveFormValidator.validateFieldInput(fileField, edgeUri)
        }
    }

    fun testCollectFormAnswersOmitsBlankOptionalFields() {
        val stringField = createIdentifierStringField()
        val optionalStringField = stringField.copy(id = "optionalPrefix", required = false, type = FormFieldType(FormFieldType.KIND_STRING))
        val numberField = FormField(id = "count", description = "Count", required = true, type = FormFieldType(FormFieldType.KIND_NUMBER))
        val boolField = FormField(id = "extractAll", description = "Extract all", required = true, defaultValue = true, type = FormFieldType(FormFieldType.KIND_BOOL))
        val fileField = FormField(id = "file", description = "Destination file", required = true, type = FormFieldType(FormFieldType.KIND_FILE, filters = listOf("dart")))
        val answers = DartInteractiveFormValidator.collectFormAnswers(
            listOf(stringField, optionalStringField, numberField, boolField, fileField),
            mapOf(
                "name" to "validName",
                "optionalPrefix" to "",
                "count" to "7",
                "extractAll" to false,
                "file" to "/tmp/target.dart",
            ),
        )
        assertEquals(4, answers.size)
        val answersById = answers.associate { it.id to it.value }
        assertEquals("validName", answersById["name"])
        assertFalse("Blank optional field must be omitted from formAnswers", answersById.containsKey("optionalPrefix"))
        assertEquals(7L, answersById["count"])
        assertEquals(false, answersById["extractAll"])
        assertTrue((answersById["file"] as String).startsWith("file:///"))
    }
}
