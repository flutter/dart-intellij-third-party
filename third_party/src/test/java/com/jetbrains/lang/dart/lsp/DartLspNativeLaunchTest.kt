/*
 * Copyright 2026 The Chromium Authors. All rights reserved.
 * Use of this source code is governed by a BSD-style license that can be
 * found in the LICENSE file.
 */
package com.jetbrains.lang.dart.lsp

import com.intellij.execution.ExecutionException
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationInfo
import com.intellij.openapi.application.ApplicationNamesInfo
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.project.BaseProjectDirectories.Companion.getBaseDirectories
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.ThrowableComputable
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.util.registry.Registry
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.newvfs.impl.VfsRootAccess
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.jetbrains.lang.dart.DartBundle
import com.jetbrains.lang.dart.analytics.Analytics
import com.jetbrains.lang.dart.sdk.DartSdk
import com.jetbrains.lang.dart.sdk.DartSdkLibUtil
import com.jetbrains.lang.dart.sdk.DartSdkUtil
import org.eclipse.lsp4j.CodeActionKind
import org.eclipse.lsp4j.InitializeParams
import java.io.File

class DartLspNativeLaunchTest : BasePlatformTestCase() {

    fun testCreateFullLspCommandLineFlagsRegistryOptionsAndEnvironment() {
        val sdkDir = createFakeSdkDir(createDartExecutable = true, executable = true)
        val sdk = configureFakeSdk(sdkDir, enableOnModule = false)
        val workDir = FileUtil.createTempDirectory("dart-lsp-workdir", null, true)

        Registry.get("dart.server.vm.options")
            .setValue("  --observe=0   -Dmsg=\"hello world\"  ", testRootDisposable)
        Registry.get("dart.server.additional.arguments")
            .setValue("--protocol-traffic-log=\"/tmp/my log.txt\" --instrumentation-log-file=C:\\Users\\dev\\das.log", testRootDisposable)
        Analytics.setEnvironmentOverridesForTests(mapOf("DASH__TEST_MARKER" to "native-lsp"), testRootDisposable)

        val expectedClientId = ApplicationNamesInfo.getInstance().fullProductName.replace(' ', '-')
        val expectedClientVersion = ApplicationInfo.getInstance().apiVersion

        val cmdWithSuppress = DartLspServerDescriptor.createFullLspCommandLine(
            sdk = sdk,
            suppressAnalytics = true,
            workDirectory = workDir.absolutePath,
        )
        assertEquals(FileUtil.toSystemDependentName(DartSdkUtil.getDartExePath(sdk)), cmdWithSuppress.exePath)
        assertEquals(workDir.canonicalPath, cmdWithSuppress.workDirectory?.canonicalPath)
        assertEquals("native-lsp", cmdWithSuppress.environment["DASH__TEST_MARKER"])

        val params = cmdWithSuppress.parametersList.parameters
        val langServerIndex = params.indexOf("language-server")
        assertTrue("language-server parameter must be present", langServerIndex >= 0)
        assertEquals(listOf("--observe=0", "-Dmsg=hello world"), params.subList(0, langServerIndex))
        assertEquals(
            listOf(
                "language-server",
                "--protocol=lsp",
                "--client-id=$expectedClientId",
                "--client-version=$expectedClientVersion",
                "--suppress-analytics",
                "--protocol-traffic-log=/tmp/my log.txt",
                "--instrumentation-log-file=C:\\Users\\dev\\das.log",
            ),
            params.subList(langServerIndex, params.size),
        )

        val cmdWithoutSuppress = DartLspServerDescriptor.createFullLspCommandLine(
            sdk = sdk,
            suppressAnalytics = false,
        )
        assertFalse(cmdWithoutSuppress.parametersList.parameters.contains("--suppress-analytics"))
        assertNull(cmdWithoutSuppress.workDirectory)
    }

    fun testCreateFullLspCommandLineThrowsWhenDartExecutableMissing() {
        val sdkDir = createFakeSdkDir(createDartExecutable = false, executable = false)
        val sdk = configureFakeSdk(sdkDir, enableOnModule = false)
        val expectedPath = FileUtil.toSystemDependentName(DartSdkUtil.getDartExePath(sdk))

        try {
            DartLspServerDescriptor.createFullLspCommandLine(sdk = sdk, suppressAnalytics = true)
            fail("Expected ExecutionException when dart executable does not exist")
        } catch (e: ExecutionException) {
            assertEquals(DartBundle.message("dart.vm.file.does.not.exist.at.0", expectedPath), e.message)
        }
    }

    fun testCreateFullLspCommandLineThrowsWhenDartExecutableNotExecutable() {
        val sdkDir = createFakeSdkDir(createDartExecutable = true, executable = false)
        val dartExe = File(FileUtil.toSystemDependentName(DartSdkUtil.getDartExePath(FileUtil.toSystemIndependentName(sdkDir.absolutePath))))
        if (dartExe.canExecute()) {
            // On Windows or when running as root, setExecutable(false) may leave the file executable.
            return
        }
        val sdk = configureFakeSdk(sdkDir, enableOnModule = false)

        try {
            DartLspServerDescriptor.createFullLspCommandLine(sdk = sdk, suppressAnalytics = true)
            fail("Expected ExecutionException when dart executable is not executable")
        } catch (e: ExecutionException) {
            assertEquals(DartBundle.message("dart.vm.file.is.not.executable.at.0", dartExe.path), e.message)
        }
    }

    fun testComputeRootsUsesLocalDartModuleRootsAndFallsBackWhenDisabled() {
        val sdkDir = createFakeSdkDir(createDartExecutable = true, executable = true)
        configureFakeSdk(sdkDir, enableOnModule = false)

        val fallbackRoots = DartLspServerDescriptor.computeRoots(project).toList()
        assertEquals(project.getBaseDirectories().sortedBy { it.path }, fallbackRoots)

        val parentDir = FileUtil.createTempDirectory("dart-lsp-roots", null, true)
        val zetaRoot = addLocalContentRoot(File(parentDir, "zeta").apply { mkdirs() })
        val alphaRoot = addLocalContentRoot(File(parentDir, "alpha").apply { mkdirs() })

        // Still disabled on the module, so the fallback remains active.
        assertEquals(
            project.getBaseDirectories().sortedBy { it.path },
            DartLspServerDescriptor.computeRoots(project).toList(),
        )

        val undoEnable = WriteAction.compute(ThrowableComputable<Disposable, RuntimeException> {
            DartSdkLibUtil.enableDartSdkAndReturnUndoingDisposable(module)
        })
        try {
            val dartRoots = DartLspServerDescriptor.computeRoots(project).toList()
            assertTrue("Expected local Dart roots in $dartRoots", dartRoots.containsAll(listOf(alphaRoot, zetaRoot)))
            assertTrue("All returned Dart roots must be local", dartRoots.all { it.isInLocalFileSystem })
            assertEquals("Dart roots should be sorted by path", dartRoots.sortedBy { it.path }, dartRoots)
            assertTrue(
                "Expected $alphaRoot before $zetaRoot in $dartRoots",
                dartRoots.indexOf(alphaRoot) < dartRoots.indexOf(zetaRoot),
            )
        } finally {
            WriteAction.run<RuntimeException> { Disposer.dispose(undoEnable) }
        }
    }

    @Suppress("DEPRECATION")
    fun testCreateInitializeParamsPopulatesProcessIdAndRootUri() {
        val descriptor = DartLspServerDescriptor(project)
        val initParams = descriptor.createInitializeParams()
        val expectedPid = ProcessHandle.current().pid().toInt()
        assertEquals(expectedPid, initParams.processId)
        assertNotNull("rootUri must never be omitted", initParams.rootUri)

        // Empty workspace roots -> empty-string rootUri, null rootPath.
        val emptyParams = InitializeParams()
        descriptor.populateRequiredInitializeParams(emptyParams, emptyList())
        assertEquals(expectedPid, emptyParams.processId)
        assertEquals("", emptyParams.rootUri)
        assertNull(emptyParams.rootPath)

        // Multiple workspace roots -> first root used for rootUri and rootPath.
        val root1 = findOrCreateLocalDir("dart-lsp-multi-1")
        val root2 = findOrCreateLocalDir("dart-lsp-multi-2")
        val multiParams = InitializeParams()
        descriptor.populateRequiredInitializeParams(multiParams, listOf(root1, root2))
        assertEquals(expectedPid, multiParams.processId)
        assertEquals(descriptor.getFileUri(root1), multiParams.rootUri)
        assertEquals(descriptor.getFilePath(root1), multiParams.rootPath)

        // Existing processId and rootUri are preserved.
        val presetParams = InitializeParams().apply {
            processId = 4242
            rootUri = "file:///custom"
            rootPath = "/custom"
        }
        descriptor.populateRequiredInitializeParams(presetParams, listOf(root1))
        assertEquals(4242, presetParams.processId)
        assertEquals("file:///custom", presetParams.rootUri)
        assertEquals("/custom", presetParams.rootPath)
    }

    fun testClientCapabilitiesIncludeAllDartCodeActionKinds() {
        val descriptor = DartLspServerDescriptor(project)
        val kinds = descriptor.clientCapabilities
            .textDocument
            ?.codeAction
            ?.codeActionLiteralSupport
            ?.codeActionKind
            ?.valueSet
        val actualKinds = requireNotNull(kinds) { "codeActionKind.valueSet must be populated" }
        val expectedKinds = setOf(
            CodeActionKind.Empty,
            CodeActionKind.QuickFix,
            CodeActionKind.Refactor,
            CodeActionKind.RefactorExtract,
            CodeActionKind.RefactorInline,
            CodeActionKind.RefactorRewrite,
            CodeActionKind.Source,
            CodeActionKind.SourceOrganizeImports,
            CodeActionKind.SourceFixAll,
            "source.sortMembers",
        )
        assertTrue(
            "Expected all Dart code action kinds $expectedKinds in $actualKinds",
            actualKinds.containsAll(expectedKinds),
        )
        assertEquals("codeActionKind.valueSet should not contain duplicates", actualKinds.toSet().size, actualKinds.size)
    }

    fun testExcludedFoldersIncludesExcludedAndSkipsPackagesAndNonDartModules() {
        val sdkDir = createFakeSdkDir(createDartExecutable = true, executable = true)
        configureFakeSdk(sdkDir, enableOnModule = false)

        val rootDir = FileUtil.createTempDirectory("dart-lsp-excl", null, true)
        val buildDir = File(rootDir, "build").apply { mkdirs() }
        val alphaDir = File(rootDir, "alpha").apply { mkdirs() }
        val packagesDir = File(rootDir, "packages").apply { mkdirs() }
        val rootVFile = addLocalContentRoot(rootDir)
        val buildUrl = requireNotNull(LocalFileSystem.getInstance().refreshAndFindFileByIoFile(buildDir)).url
        val alphaUrl = requireNotNull(LocalFileSystem.getInstance().refreshAndFindFileByIoFile(alphaDir)).url
        val packagesUrl = requireNotNull(LocalFileSystem.getInstance().refreshAndFindFileByIoFile(packagesDir)).url

        ModuleRootModificationUtil.updateModel(module) { model ->
            val entry = model.contentEntries.first { it.file == rootVFile }
            entry.addExcludeFolder(buildUrl)
            entry.addExcludeFolder(alphaUrl)
            entry.addExcludeFolder(packagesUrl)
        }

        val expectedAlpha = FileUtil.toSystemDependentName(alphaDir.canonicalPath)
        val expectedBuild = FileUtil.toSystemDependentName(buildDir.canonicalPath)
        val expectedPackages = FileUtil.toSystemDependentName(packagesDir.canonicalPath)

        // Dart SDK is disabled on the module -> module exclusions are ignored.
        val disabledExcluded = DartLspWorkspaceConfiguration.excludedFolders(project)
            .map { FileUtil.toSystemDependentName(File(it).canonicalPath) }
        assertFalse(disabledExcluded.contains(expectedBuild))
        assertFalse(disabledExcluded.contains(expectedAlpha))

        val undoEnable = WriteAction.compute(ThrowableComputable<Disposable, RuntimeException> {
            DartSdkLibUtil.enableDartSdkAndReturnUndoingDisposable(module)
        })
        try {
            val rawExcluded = DartLspWorkspaceConfiguration.excludedFolders(project)
            assertEquals("Excluded folders should be sorted", rawExcluded.sorted(), rawExcluded)
            val canonicalExcluded = rawExcluded.map { FileUtil.toSystemDependentName(File(it).canonicalPath) }
            assertTrue("Expected $expectedAlpha in $canonicalExcluded", canonicalExcluded.contains(expectedAlpha))
            assertTrue("Expected $expectedBuild in $canonicalExcluded", canonicalExcluded.contains(expectedBuild))
            assertFalse("packages folder must be omitted", canonicalExcluded.contains(expectedPackages))

            // Bridge mode (the unit-test default) omits analysisExcludedFolders.
            val section = DartLspWorkspaceConfiguration.buildDartSection(project)
            assertFalse("buildDartSection must not emit analysisExcludedFolders in Bridge mode", section.has("analysisExcludedFolders"))
        } finally {
            WriteAction.run<RuntimeException> { Disposer.dispose(undoEnable) }
        }
    }

    private fun createFakeSdkDir(createDartExecutable: Boolean, executable: Boolean): File {
        val sdkDir = FileUtil.createTempDirectory("fake-dart-sdk", null, true)
        File(sdkDir, "version").writeText("3.14.0\n")
        File(sdkDir, "lib/core").mkdirs()
        File(sdkDir, "lib/core/core.dart").writeText("// stub\n")
        if (createDartExecutable) {
            val exePath = FileUtil.toSystemDependentName(
                DartSdkUtil.getDartExePath(FileUtil.toSystemIndependentName(sdkDir.absolutePath)),
            )
            val exeFile = File(exePath)
            exeFile.parentFile.mkdirs()
            exeFile.writeText("#!/bin/sh\n")
            exeFile.setExecutable(executable)
        }
        return sdkDir
    }

    private fun configureFakeSdk(sdkDir: File, enableOnModule: Boolean): DartSdk {
        val sdkPath = FileUtil.toSystemIndependentName(sdkDir.absolutePath)
        VfsRootAccess.allowRootAccess(testRootDisposable, sdkDir.absolutePath)
        LocalFileSystem.getInstance().refreshAndFindFileByIoFile(sdkDir)
        WriteAction.run<RuntimeException> {
            Disposer.register(
                testRootDisposable,
                DartSdkLibUtil.configureDartSdkAndReturnUndoingDisposable(project, sdkPath),
            )
            if (enableOnModule) {
                Disposer.register(
                    testRootDisposable,
                    DartSdkLibUtil.enableDartSdkAndReturnUndoingDisposable(module),
                )
            }
        }
        return requireNotNull(DartSdk.getDartSdk(project)) { "Failed to configure fake Dart SDK at $sdkPath" }
    }

    private fun findOrCreateLocalDir(prefix: String): VirtualFile {
        val dir = FileUtil.createTempDirectory(prefix, null, true)
        VfsRootAccess.allowRootAccess(testRootDisposable, dir.absolutePath)
        return requireNotNull(LocalFileSystem.getInstance().refreshAndFindFileByIoFile(dir)) {
            "Could not refresh temp dir $dir"
        }
    }

    private fun addLocalContentRoot(dir: File): VirtualFile {
        VfsRootAccess.allowRootAccess(testRootDisposable, dir.absolutePath)
        val vFile = requireNotNull(LocalFileSystem.getInstance().refreshAndFindFileByIoFile(dir)) {
            "Could not refresh content root $dir"
        }
        ModuleRootModificationUtil.addContentRoot(module, vFile)
        Disposer.register(testRootDisposable) {
            ModuleRootModificationUtil.updateModel(module) { model ->
                model.contentEntries.filter { it.file == vFile }.forEach(model::removeContentEntry)
            }
        }
        return vFile
    }
}
