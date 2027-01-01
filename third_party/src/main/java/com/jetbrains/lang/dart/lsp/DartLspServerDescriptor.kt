/*
 * Copyright 2026 The Chromium Authors. All rights reserved.
 * Use of this source code is governed by a BSD-style license that can be
 * found in the LICENSE file.
 */
package com.jetbrains.lang.dart.lsp

import com.intellij.execution.ExecutionException
import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.icons.AllIcons
import com.intellij.ide.BrowserUtil
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.application.ApplicationInfo
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ApplicationNamesInfo
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.components.serviceIfCreated
import com.intellij.openapi.editor.colors.TextAttributesKey
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.BaseProjectDirectories.Companion.getBaseDirectories
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.util.Computable
import com.intellij.openapi.util.NlsSafe
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.util.io.OSAgnosticPathUtil
import com.intellij.openapi.util.registry.Registry
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.platform.dartlsp.api.Lsp4jClient
import com.intellij.platform.dartlsp.api.Lsp4jServer
import com.intellij.platform.dartlsp.api.LspCommunicationChannel
import com.intellij.platform.dartlsp.api.LspServer
import com.intellij.platform.dartlsp.api.LspServerDescriptor
import com.intellij.platform.dartlsp.api.LspServerListener
import com.intellij.platform.dartlsp.api.LspServerManager
import com.intellij.platform.dartlsp.api.LspServerNotificationsHandler
import com.intellij.platform.dartlsp.api.LspServerState
import com.jetbrains.lang.dart.analyzer.DartLocalFileInfo
import com.jetbrains.lang.dart.analyzer.getDartFileInfo
import com.jetbrains.lang.dart.ide.errorTreeView.DartProblemsView
import com.intellij.platform.dartlsp.api.customization.LspCallHierarchySupport
import com.intellij.platform.dartlsp.api.customization.LspCodeActionsCustomizer
import com.intellij.platform.dartlsp.api.customization.LspCodeActionsDisabled
import com.intellij.platform.dartlsp.api.customization.LspCodeActionsSupport
import com.intellij.platform.dartlsp.api.customization.LspCodeLensDisabled
import com.intellij.platform.dartlsp.api.customization.LspCommandsCustomizer
import com.intellij.platform.dartlsp.api.customization.LspCommandsDisabled
import com.intellij.platform.dartlsp.api.customization.LspCommandsSupport
import com.intellij.platform.dartlsp.api.customization.LspCompletionCustomizer
import com.intellij.platform.dartlsp.api.customization.LspCompletionDisabled
import com.intellij.platform.dartlsp.api.customization.LspCompletionSupport
import com.intellij.platform.dartlsp.api.customization.LspCustomization
import com.intellij.platform.dartlsp.api.customization.LspDiagnosticsCustomizer
import com.intellij.platform.dartlsp.api.customization.LspDiagnosticsDisabled
import com.intellij.platform.dartlsp.api.customization.LspDiagnosticsSupport
import com.intellij.platform.dartlsp.api.customization.LspDocumentColorDisabled
import com.intellij.platform.dartlsp.api.customization.LspDocumentHighlightsCustomizer
import com.intellij.platform.dartlsp.api.customization.LspDocumentHighlightsSupport
import com.intellij.platform.dartlsp.api.customization.LspDocumentLinkDisabled
import com.intellij.platform.dartlsp.api.customization.LspDocumentSymbolCustomizer
import com.intellij.platform.dartlsp.api.customization.LspDocumentSymbolDisabled
import com.intellij.platform.dartlsp.api.customization.LspDocumentSymbolSupport
import com.intellij.platform.dartlsp.api.customization.LspFindReferencesCustomizer
import com.intellij.platform.dartlsp.api.customization.LspFindReferencesDisabled
import com.intellij.platform.dartlsp.api.customization.LspFindReferencesSupport
import com.intellij.platform.dartlsp.api.customization.LspFoldingRangeDisabled
import com.intellij.platform.dartlsp.api.customization.LspFormattingCustomizer
import com.intellij.platform.dartlsp.api.customization.LspFormattingDisabled
import com.intellij.platform.dartlsp.api.customization.LspFormattingSupport
import com.intellij.platform.dartlsp.api.customization.LspGoToDefinitionCustomizer
import com.intellij.platform.dartlsp.api.customization.LspGoToDefinitionDisabled
import com.intellij.platform.dartlsp.api.customization.LspGoToDefinitionSupport
import com.intellij.platform.dartlsp.api.customization.LspGoToImplementationCustomizer
import com.intellij.platform.dartlsp.api.customization.LspGoToImplementationDisabled
import com.intellij.platform.dartlsp.api.customization.LspGoToImplementationSupport
import com.intellij.platform.dartlsp.api.customization.LspGoToTypeDefinitionSupport
import com.intellij.platform.dartlsp.api.customization.LspHoverSupport
import com.intellij.platform.dartlsp.api.customization.LspInlayHintCustomizer
import com.intellij.platform.dartlsp.api.customization.LspInlayHintDisabled
import com.intellij.platform.dartlsp.api.customization.LspIntentionAction
import com.intellij.platform.dartlsp.api.customization.LspOptimizeImportsCustomizer
import com.intellij.platform.dartlsp.api.customization.LspOptimizeImportsDisabled
import com.intellij.platform.dartlsp.api.customization.LspOptimizeImportsSupport
import com.intellij.platform.dartlsp.api.customization.LspRenameCustomizer
import com.intellij.platform.dartlsp.api.customization.LspRenameDisabled
import com.intellij.platform.dartlsp.api.customization.LspRenameSupport
import com.intellij.platform.dartlsp.api.customization.LspSelectionRangeDisabled
import com.intellij.platform.dartlsp.api.customization.LspSemanticTokensCustomizer
import com.intellij.platform.dartlsp.api.customization.LspSemanticTokensDisabled
import com.intellij.platform.dartlsp.api.customization.LspSemanticTokensSupport
import com.intellij.platform.dartlsp.api.customization.LspSignatureHelpSupport
import com.intellij.platform.dartlsp.api.customization.LspTypeHierarchySupport
import com.intellij.platform.dartlsp.api.customization.LspWorkspaceSymbolDisabled
import com.intellij.psi.PsiFile
import com.intellij.util.execution.ParametersListUtil
import com.intellij.util.io.URLUtil
import com.jetbrains.lang.dart.DartBundle
import com.jetbrains.lang.dart.DartEditorListener
import com.jetbrains.lang.dart.DartFileType
import com.jetbrains.lang.dart.analytics.Analytics
import com.jetbrains.lang.dart.analyzer.DartAnalysisServerService
import com.jetbrains.lang.dart.highlight.DartSyntaxHighlighterColors
import com.jetbrains.lang.dart.ide.toolingDaemon.DartToolingDaemonService
import com.jetbrains.lang.dart.logging.PluginLogger
import com.jetbrains.lang.dart.sdk.DartConfigurable
import com.jetbrains.lang.dart.sdk.DartSdk
import com.jetbrains.lang.dart.sdk.DartSdkLibUtil
import com.jetbrains.lang.dart.sdk.DartSdkUtil
import org.eclipse.lsp4j.ClientCapabilities
import org.eclipse.lsp4j.CodeAction
import org.eclipse.lsp4j.CodeActionCapabilities
import org.eclipse.lsp4j.CodeActionKind
import org.eclipse.lsp4j.CodeActionKindCapabilities
import org.eclipse.lsp4j.CodeActionLiteralSupportCapabilities
import org.eclipse.lsp4j.CompletionItem
import org.eclipse.lsp4j.CompletionItemKind
import org.eclipse.lsp4j.ConfigurationItem
import org.eclipse.lsp4j.InitializeParams
import org.eclipse.lsp4j.InitializeResult
import org.eclipse.lsp4j.MessageActionItem
import org.eclipse.lsp4j.MessageType
import org.eclipse.lsp4j.PublishDiagnosticsCapabilities
import org.eclipse.lsp4j.PublishDiagnosticsParams
import org.eclipse.lsp4j.SemanticTokenModifiers
import org.eclipse.lsp4j.SemanticTokenTypes
import org.eclipse.lsp4j.ShowMessageRequestParams
import org.eclipse.lsp4j.TextDocumentClientCapabilities
import java.io.File
import java.net.URI
import java.net.URISyntaxException
import java.util.Locale
import java.util.MissingResourceException
import java.util.concurrent.CompletableFuture
import javax.swing.Icon

/**
 * Configuration descriptor that defines how the JetBrains LSP client communicates with the Dart Analysis Server.
 *
 * Supports two transport modes controlled by [DartFullLspMode]:
 * - **Full LSP mode**: launches `dart language-server --protocol=lsp` directly over [LspCommunicationChannel.StdIO].
 * - **Bridge mode**: connects over a loopback [LspCommunicationChannel.Socket] (`startProcess = false`)
 *   to the in-process [DartBridgeLspServerManager].
 */
class DartLspServerDescriptor(project: Project) :
    LspServerDescriptor(project, presentableName(), *initialRoots(project)) {

    internal val isFullLsp: Boolean = DartFullLspMode.isEnabled()
    internal val sdkHomePath: String?
    internal val sdkVersion: String?

    init {
        val sdk = if (isFullLsp) {
            ApplicationManager.getApplication().runReadAction(Computable<DartSdk?> {
                if (project.isDisposed) null else DartSdk.getDartSdk(project)
            })
        } else {
            null
        }
        sdkHomePath = sdk?.homePath
        sdkVersion = sdk?.version
    }

    override val lsp4jServerClass: Class<out Lsp4jServer> = DartLanguageServer::class.java

    override fun createLsp4jClient(handler: LspServerNotificationsHandler): Lsp4jClient =
        DartLsp4jClient(project, handler)

    override val lspServerListener: LspServerListener = object : LspServerListener {
        override fun serverInitialized(params: InitializeResult) {
            // If the Dart Tooling Daemon (DTD) started before the LSP server (or if the LSP server was
            // restarted), connect the newly initialized LSP server to the running DTD instance.
            val dtdUri = project.getServiceIfCreated(DartToolingDaemonService::class.java)?.uri
            if (dtdUri != null) {
                DartLspService.connectToDtd(project, dtdUri)
            }

            if (isFullLsp && !project.isDisposed) {
                ApplicationManager.getApplication().invokeLater({
                    if (!project.isDisposed) {
                        val problemsView = DartProblemsView.getInstance(project)
                        problemsView.clearNotifications()
                        problemsView.setCurrentFile(DartEditorListener.getCurrentOpenFile(project))
                    }
                }, ModalityState.nonModal(), project.disposed)
            }
        }

        override fun serverStopped(shutdownNormally: Boolean) {
            if (!isFullLsp || project.isDisposed || hasOtherRunningServer()) return
            project.serviceIfCreated<DartLspConfigurationSync>()?.serverStopped()
            if (project.isOpen) {
                ApplicationManager.getApplication().invokeLater({
                    if (project.isDisposed || hasOtherRunningServer()) return@invokeLater
                    if (shutdownNormally) {
                        project.serviceIfCreated<DartProblemsView>()?.clearAll()
                    } else {
                        val problemsView = DartProblemsView.getInstance(project)
                        problemsView.clearAll()
                        problemsView.showErrorNotificationTerse(DartBundle.message("analysis.server.terminated"))
                    }
                }, ModalityState.nonModal(), project.disposed)
            }
        }
    }

    private fun hasOtherRunningServer(): Boolean =
        project.serviceIfCreated<LspServerManager>()
            ?.getServersForProvider(DartLspServerSupportProvider::class.java)
            ?.any { it.descriptor !== this && it.state == LspServerState.Running } == true

    override fun createInitializeParams(): InitializeParams =
        super.createInitializeParams().also { populateRequiredInitializeParams(it, roots.asList()) }

    internal fun populateRequiredInitializeParams(params: InitializeParams, workspaceRoots: List<VirtualFile>) {
        // dart language-server validates LSP InitializeParams strictly and rejects `initialize`
        // with -32602 when `processId` or `rootUri` is omitted/undefined (LSP4J omits null fields).
        if (params.processId == null) {
            params.processId = ProcessHandle.current().pid().toInt()
        }
        // LspServerDescriptor only populates `rootUri` when `roots.size == 1`, so multi-root (or empty-root)
        // projects need an explicit `rootUri` while `workspaceFolders` carries all workspace roots.
        @Suppress("DEPRECATION")
        if (params.rootUri == null) {
            val firstRoot = workspaceRoots.firstOrNull()
            if (firstRoot != null) {
                params.rootUri = getFileUri(firstRoot)
                params.rootPath = getFilePath(firstRoot)
            } else {
                params.rootUri = ""
            }
        }
    }

    override val clientCapabilities: ClientCapabilities
        get() = super.clientCapabilities.apply {
            val td = textDocument ?: TextDocumentClientCapabilities().also { textDocument = it }
            val pd = td.publishDiagnostics ?: PublishDiagnosticsCapabilities().also { td.publishDiagnostics = it }
            pd.relatedInformation = true
            pd.codeDescriptionSupport = true
            val ca = td.codeAction ?: CodeActionCapabilities().also { td.codeAction = it }
            val literalSupport = ca.codeActionLiteralSupport
                ?: CodeActionLiteralSupportCapabilities().also { ca.codeActionLiteralSupport = it }
            val mergedKinds = LinkedHashSet(literalSupport.codeActionKind?.valueSet.orEmpty()).apply {
                addAll(DART_CODE_ACTION_KINDS)
            }
            literalSupport.codeActionKind = CodeActionKindCapabilities(mergedKinds.toList())
            experimental = mapOf(
                "closingLabels" to emptyMap<String, Any>(),
                "supportsWindowShowMessageRequest" to true,
            )
        }

    override fun createInitializationOptions(): Any = mapOf(
        "closingLabels" to true,
        "allowOpenUri" to true,
    )

    override fun getWorkspaceConfiguration(item: ConfigurationItem): Any? {
        if (item.section == DartLspWorkspaceConfiguration.SECTION) {
            val section = DartLspWorkspaceConfiguration.buildDartSection(project)
            DartLspConfigurationSync.getInstance(project).configurationSentToServer(section)
            return section
        }
        return super.getWorkspaceConfiguration(item)
    }

    override fun isSupportedFile(file: VirtualFile): Boolean {
        return DartAnalysisServerService.isFileNameRespectedByAnalysisServer(file.name)
    }

    @Throws(ExecutionException::class)
    override fun createCommandLine(): GeneralCommandLine {
        val sdk = ApplicationManager.getApplication().runReadAction(Computable<DartSdk?> {
            if (project.isDisposed) null else DartSdk.getDartSdk(project)
        }) ?: throw ExecutionException("Dart SDK is not configured for project ${project.name}")
        val suppressAnalytics = Analytics.getConfiguration(sdk, project).suppressAnalytics
        // Inherit the IDE's working directory (like legacy DAS, DTD, and DevTools; see #922)
        // so Windows does not lock the SDK or project directory while the server runs.
        return createFullLspCommandLine(sdk, suppressAnalytics)
    }

    /**
     * Re-implements [LspServerDescriptor.getFileUri] to preserve uppercase Windows drive letters (`C:`).
     *
     * By default, the underlying JetBrains [LspServerDescriptor.getFileUri] lowercases drive letters (`c%3A`)
     * to match VS Code conventions. However, legacy server messages sent by the Dart plugin (such as file
     * synchronizations via `analysis.updateContent`) use uppercase drive letters derived from IntelliJ VFS paths.
     * Because the Analysis Server evaluates path strings case-sensitively, a casing discrepancy between legacy
     * and LSP-over-legacy requests causes the server to treat the same file as two distinct contexts, leading
     * to duplicate analysis errors and sticky markers (see dart-lang/sdk#63819).
     */
    override fun getFileUri(file: VirtualFile): String {
        val escapedPath = URLUtil.encodePath(getFilePath(file))
        val url = VirtualFileManager.constructUrl(URLUtil.FILE_PROTOCOL, escapedPath)
        val uri = VfsUtil.toUri(url)?.toString() ?: url
        val prefix = "file:///"
        if (uri.startsWith(prefix) && OSAgnosticPathUtil.startsWithWindowsDrive(uri.substring(prefix.length))) {
            return prefix + uri[prefix.length].uppercase() + uri.substring(prefix.length + 1)
        }
        return uri
    }

    override val lspCommunicationChannel: LspCommunicationChannel
        get() {
            if (isFullLsp) {
                return LspCommunicationChannel.StdIO
            }
            val manager = project.getService(DartBridgeLspServerManager::class.java)
            val port = manager.port
            // The JetBrains LSP framework calls this getter to determine how to connect to the server.
            // We return a Socket channel pointing to the random port allocated by our Bridge Manager.
            // 'startProcess = false' tells the platform that the server process is already running 
            // (managed by DartBridgeLspServerManager) and it should only establish a socket connection.
            if (port == -1) {
                return LspCommunicationChannel.Socket(0, startProcess = false)
            }
            return LspCommunicationChannel.Socket(port, startProcess = false)
        }

    override val lspCustomization: LspCustomization = object : LspCustomization() {
        override val hoverCustomizer = LspHoverSupport()
        
        override val goToDefinitionCustomizer: LspGoToDefinitionCustomizer
            get() = if (DartAnalysisServerService.isLspNavigationEnabled(project)) {
                LspGoToDefinitionSupport()
            } else {
                LspGoToDefinitionDisabled
            }
        override val goToTypeDefinitionCustomizer = LspGoToTypeDefinitionSupport()
        override val goToImplementationCustomizer: LspGoToImplementationCustomizer
            get() = if (DartConfigurable.isExperimentalLspFeaturesEnabled(project)) {
                LspGoToImplementationSupport()
            } else {
                LspGoToImplementationDisabled
            }
        override val completionCustomizer: LspCompletionCustomizer
            get() = if (DartAnalysisServerService.isLspCompletionEnabled(project)) {
                DartLspCompletionSupport
            } else {
                LspCompletionDisabled
            }
        override val semanticTokensCustomizer: LspSemanticTokensCustomizer
            get() = if (DartAnalysisServerService.isLspHighlightingEnabled(project)) {
                DartLspSemanticTokensSupport
            } else {
                LspSemanticTokensDisabled
            }
        override val diagnosticsCustomizer: LspDiagnosticsCustomizer
            get() = if (DartAnalysisServerService.isLspPublishDiagnosticsEnabled(project)) {
                LspDiagnosticsSupport()
            } else {
                LspDiagnosticsDisabled
            }
        override val codeActionsCustomizer: LspCodeActionsCustomizer
            get() = if (DartConfigurable.isLspCodeActionsEnabled(project)) {
                DartLspCodeActionsSupport
            } else {
                LspCodeActionsDisabled
            }
        override val commandsCustomizer: LspCommandsCustomizer
            get() = if (DartConfigurable.isLspCodeActionsEnabled(project)) {
                LspCommandsSupport()
            } else {
                LspCommandsDisabled
            }
        override val formattingCustomizer: LspFormattingCustomizer
            get() = if (DartConfigurable.isExperimentalLspFeaturesEnabled(project)) {
                DartLspFormattingSupport
            } else {
                LspFormattingDisabled
            }
        override val findReferencesCustomizer: LspFindReferencesCustomizer
            get() = if (DartAnalysisServerService.isLspReferencesEnabled(project)) {
                LspFindReferencesSupport()
            } else {
                LspFindReferencesDisabled
            }
        override val optimizeImportsCustomizer: LspOptimizeImportsCustomizer
            get() = if (DartConfigurable.isLspCodeActionsEnabled(project)) {
                LspOptimizeImportsSupport()
            } else {
                LspOptimizeImportsDisabled
            }
        override val documentColorCustomizer = LspDocumentColorDisabled
        override val documentLinkCustomizer = LspDocumentLinkDisabled
        override val foldingRangeCustomizer = LspFoldingRangeDisabled
        override val inlayHintCustomizer: LspInlayHintCustomizer
            get() = if (DartAnalysisServerService.isLspInlayHintsEnabled(project)) {
                DartLspInlayHintSupport(project)
            } else {
                LspInlayHintDisabled
            }
        override val documentHighlightsCustomizer: LspDocumentHighlightsCustomizer =
            object : LspDocumentHighlightsSupport() {
                // The default implementation only serves plain-text/TextMate files.
                override fun shouldAskServerForDocumentHighlights(psiFile: PsiFile): Boolean = true
            }
        override val signatureHelpCustomizer = LspSignatureHelpSupport()
        override val documentSymbolCustomizer: LspDocumentSymbolCustomizer
            get() = if (DartConfigurable.isExperimentalLspFeaturesEnabled(project)) {
                LspDocumentSymbolSupport()
            } else {
                LspDocumentSymbolDisabled
            }
        override val workspaceSymbolCustomizer = LspWorkspaceSymbolDisabled
        override val callHierarchyCustomizer = LspCallHierarchySupport()
        override val typeHierarchyCustomizer = LspTypeHierarchySupport()

        override val selectionRangeCustomizer = LspSelectionRangeDisabled
        override val codeLensCustomizer = LspCodeLensDisabled
        override val renameCustomizer: LspRenameCustomizer
            get() = if (DartAnalysisServerService.isLspRenameEnabled(project)) {
                DartLspRenameSupport
            } else {
                LspRenameDisabled
            }
    }

    companion object {
        private fun presentableName(): String =
            if (DartFullLspMode.isEnabled()) "Dart Analysis Server" else "Dart (Bridge)"

        private fun initialRoots(project: Project): Array<VirtualFile> =
            if (DartFullLspMode.isEnabled()) computeRoots(project) else project.getBaseDirectories().toTypedArray()

        private val DART_CODE_ACTION_KINDS = listOf(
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

        /**
         * Collects local content roots of Dart-enabled modules (mirroring `DartServerRootsHandler`),
         * falling back to [Project.getBaseDirectories] when no local Dart module roots exist.
         *
         * Results are sorted by [VirtualFile.getPath] so root order stays stable for both
         * `LspServerManagerImpl`'s order-sensitive server ID and `DartLspService`'s restart check.
         */
        internal fun computeRoots(project: Project): Array<VirtualFile> =
            ApplicationManager.getApplication().runReadAction(Computable {
                if (project.isDisposed) return@Computable emptyArray()
                val dartRoots = LinkedHashSet<VirtualFile>()
                for (module in DartSdkLibUtil.getModulesWithDartSdkEnabled(project)) {
                    ProgressManager.checkCanceled()
                    if (module.isDisposed) continue
                    for (contentEntry in ModuleRootManager.getInstance(module).contentEntries) {
                        ProgressManager.checkCanceled()
                        val file = contentEntry.file
                        if (file != null && file.isInLocalFileSystem) {
                            dartRoots.add(file)
                        }
                    }
                }
                val roots = if (dartRoots.isNotEmpty()) dartRoots else project.getBaseDirectories()
                roots.sortedBy { it.path }.toTypedArray()
            })

        /**
         * Builds the command line to launch `dart language-server --protocol=lsp` directly over stdio,
         * mirroring the legacy launch flags and propagating `DASH__*` analytics environment variables.
         */
        @Throws(ExecutionException::class)
        internal fun createFullLspCommandLine(
            sdk: DartSdk,
            suppressAnalytics: Boolean,
            workDirectory: String? = null,
        ): GeneralCommandLine {
            val runtimePath = resolveDartExecutable(sdk)
            val clientId = ApplicationNamesInfo.getInstance().fullProductName.replace(' ', '-')
            val clientVersion = ApplicationInfo.getInstance().apiVersion
            val commandLine = GeneralCommandLine(runtimePath).apply {
                addParameters(ParametersListUtil.parse(readRegistryString("dart.server.vm.options")))
                addParameter("language-server")
                addParameter("--protocol=lsp")
                addParameter("--client-id=$clientId")
                addParameter("--client-version=$clientVersion")
                if (suppressAnalytics) {
                    addParameter("--suppress-analytics")
                }
                addParameters(ParametersListUtil.parse(readRegistryString("dart.server.additional.arguments")))
                if (!workDirectory.isNullOrEmpty()) {
                    withWorkDirectory(workDirectory)
                }
            }
            Analytics.updateEnvironment(commandLine)
            return commandLine
        }

        @Throws(ExecutionException::class)
        private fun resolveDartExecutable(sdk: DartSdk): String {
            val runtimePath = FileUtil.toSystemDependentName(DartSdkUtil.getDartExePath(sdk))
            val runtimeFile = File(runtimePath)
            if (!runtimeFile.exists()) {
                throw ExecutionException(DartBundle.message("dart.vm.file.does.not.exist.at.0", runtimePath))
            }
            if (!runtimeFile.canExecute()) {
                throw ExecutionException(DartBundle.message("dart.vm.file.is.not.executable.at.0", runtimePath))
            }
            return runtimePath
        }

        private fun readRegistryString(key: String): String =
            try {
                Registry.stringValue(key)
            } catch (_: MissingResourceException) {
                ""
            }
    }
}

private object DartLspRenameSupport : LspRenameSupport() {
    // The default serves only files without PSI. Dart files are renamed by the server at the caret, so the rename doesn't
    // depend on resolving PSI. Not for pubspec.yaml and analysis_options.yaml: the server has them open but doesn't rename in them.
    override fun shouldRunRename(psiFile: PsiFile): Boolean = psiFile.fileType == DartFileType.INSTANCE
}

private object DartLspFormattingSupport : LspFormattingSupport() {
    override fun shouldFormatThisFileExclusivelyByServer(
        file: VirtualFile,
        ideCanFormatThisFileItself: Boolean,
        serverExplicitlyWantsToFormatThisFile: Boolean
    ): Boolean = file.isInLocalFileSystem && file.extension.equals("dart", ignoreCase = true)
}

object DartLspCodeActionsSupport : LspCodeActionsSupport() {
    /**
     * Excludes whole-file LSP `Source` code actions (`source` and `source.*`, such as
     * `source.sortMembers`, `source.organizeImports`, and `source.fixAll`) from the `Alt+Enter`
     * intention menu (dart-lang/sdk#64939).
     *
     * JetBrains' `LspIntentionActionService` requests `textDocument/codeAction` with `only = null`
     * and only filters out `quickfix*`, so whole-file `Source` actions otherwise crowd cursor-specific
     * assists/refactorings and consume slots in the fixed `LspIntention0..14` pool. Whole-file Organize
     * Imports and Sort Members have dedicated IDE actions under the **Code** menu, and per-diagnostic
     * quick fixes (including "Fix all '<lint>' in file", which uses `quickfix.*`) go through
     * [createQuickFix] and remain untouched.
     */
    override fun createIntentionAction(lspServer: LspServer, codeAction: CodeAction): LspIntentionAction? {
        if (codeAction.kind == CodeActionKind.Source ||
            codeAction.kind?.startsWith("${CodeActionKind.Source}.") == true
        ) {
            return null
        }
        return super.createIntentionAction(lspServer, codeAction)
    }
}

object DartLspCompletionSupport : LspCompletionSupport() {
    public override fun getIcon(item: CompletionItem): Icon? = when (item.kind) {
        CompletionItemKind.Constructor -> AllIcons.Nodes.ClassInitializer
        CompletionItemKind.Function -> AllIcons.Nodes.Lambda
        else -> super.getIcon(item)
    }
}

object DartLspSemanticTokensSupport : LspSemanticTokensSupport() {
    override fun shouldAskServerForSemanticTokens(psiFile: PsiFile): Boolean {
        return psiFile.fileType == DartFileType.INSTANCE
    }

    override fun getTextAttributesKey(tokenType: String, modifiers: List<String>): TextAttributesKey? {
        val isDecl = modifiers.contains(SemanticTokenModifiers.Declaration)
        val isStatic = modifiers.contains(SemanticTokenModifiers.Static)
        val isInstance = modifiers.contains("instance")
        // Custom modifier added in Dart SDK 3.15.0-67.0.dev (dart-lang/sdk#64621).
        val isTearOff = modifiers.contains("tearOff")

        if (modifiers.contains("annotation") || tokenType == "annotation") {
            return DartSyntaxHighlighterColors.ANNOTATION
        }

        return when (tokenType) {
            SemanticTokenTypes.Class -> when {
                modifiers.contains("constructor") -> DartSyntaxHighlighterColors.CONSTRUCTOR
                modifiers.contains("mixin") -> DartSyntaxHighlighterColors.MIXIN
                modifiers.contains("extensionType") -> DartSyntaxHighlighterColors.EXTENSION_TYPE
                modifiers.contains("extension") -> DartSyntaxHighlighterColors.EXTENSION
                else -> DartSyntaxHighlighterColors.CLASS
            }

            SemanticTokenTypes.Enum -> DartSyntaxHighlighterColors.ENUM
            SemanticTokenTypes.EnumMember -> DartSyntaxHighlighterColors.ENUM_CONSTANT
            SemanticTokenTypes.TypeParameter -> DartSyntaxHighlighterColors.TYPE_PARAMETER
            SemanticTokenTypes.Type -> when {
                modifiers.contains("functionTypeAlias") -> DartSyntaxHighlighterColors.FUNCTION_TYPE_ALIAS
                modifiers.contains("typeAlias") -> DartSyntaxHighlighterColors.TYPE_ALIAS
                // Since 3.15.0-67.0.dev every typedef carries an alias modifier, so a bare `type` is `dynamic` (TYPE_NAME_DYNAMIC).
                else -> DartSyntaxHighlighterColors.TYPE_NAME_DYNAMIC
            }

            SemanticTokenTypes.Method -> when {
                modifiers.contains("constructor") ->
                    if (isTearOff) DartSyntaxHighlighterColors.CONSTRUCTOR_TEAR_OFF else DartSyntaxHighlighterColors.CONSTRUCTOR
                isStatic -> when {
                    isTearOff -> DartSyntaxHighlighterColors.STATIC_METHOD_TEAR_OFF
                    isDecl -> DartSyntaxHighlighterColors.STATIC_METHOD_DECLARATION
                    else -> DartSyntaxHighlighterColors.STATIC_METHOD_REFERENCE
                }
                else -> when {
                    isTearOff -> DartSyntaxHighlighterColors.INSTANCE_METHOD_TEAR_OFF
                    isDecl -> DartSyntaxHighlighterColors.INSTANCE_METHOD_DECLARATION
                    else -> DartSyntaxHighlighterColors.INSTANCE_METHOD_REFERENCE
                }
            }

            // DAS marks top-level functions (declarations, references, and tear-offs) with `static`; local functions have no `static`.
            SemanticTokenTypes.Function -> when {
                isStatic -> when {
                    isTearOff -> DartSyntaxHighlighterColors.TOP_LEVEL_FUNCTION_TEAR_OFF
                    isDecl -> DartSyntaxHighlighterColors.TOP_LEVEL_FUNCTION_DECLARATION
                    else -> DartSyntaxHighlighterColors.TOP_LEVEL_FUNCTION_REFERENCE
                }
                isTearOff -> DartSyntaxHighlighterColors.LOCAL_FUNCTION_TEAR_OFF
                isDecl -> DartSyntaxHighlighterColors.LOCAL_FUNCTION_DECLARATION
                else -> DartSyntaxHighlighterColors.LOCAL_FUNCTION_REFERENCE
            }

            // Known gap: DAS emits identical type/modifiers for getters and setters, so setters use the getter keys.
            SemanticTokenTypes.Property -> when {
                isStatic -> if (isDecl) DartSyntaxHighlighterColors.STATIC_GETTER_DECLARATION else DartSyntaxHighlighterColors.STATIC_GETTER_REFERENCE
                isInstance -> if (isDecl) DartSyntaxHighlighterColors.INSTANCE_GETTER_DECLARATION else DartSyntaxHighlighterColors.INSTANCE_GETTER_REFERENCE
                else -> if (isDecl) DartSyntaxHighlighterColors.TOP_LEVEL_GETTER_DECLARATION else DartSyntaxHighlighterColors.TOP_LEVEL_GETTER_REFERENCE
            }

            SemanticTokenTypes.Variable -> when {
                modifiers.contains("importPrefix") -> DartSyntaxHighlighterColors.IMPORT_PREFIX
                // Known gap: static field and top-level variable declarations are both emitted as [declaration, static].
                isStatic -> DartSyntaxHighlighterColors.STATIC_FIELD_DECLARATION
                isInstance -> if (isDecl) DartSyntaxHighlighterColors.INSTANCE_FIELD_DECLARATION else DartSyntaxHighlighterColors.INSTANCE_FIELD_REFERENCE
                // Known gap: dynamic local variables/parameters are not distinguished on the wire.
                isDecl -> DartSyntaxHighlighterColors.LOCAL_VARIABLE_DECLARATION
                else -> DartSyntaxHighlighterColors.LOCAL_VARIABLE_REFERENCE
            }

            SemanticTokenTypes.Parameter -> if (isDecl) DartSyntaxHighlighterColors.PARAMETER_DECLARATION else DartSyntaxHighlighterColors.PARAMETER_REFERENCE
            "label" -> DartSyntaxHighlighterColors.LABEL
            SemanticTokenTypes.Namespace -> DartSyntaxHighlighterColors.LIBRARY_NAME
            SemanticTokenTypes.Keyword -> DartSyntaxHighlighterColors.KEYWORD
            SemanticTokenTypes.String -> if (modifiers.contains("escape")) DartSyntaxHighlighterColors.VALID_STRING_ESCAPE else null
            // Covers IDENTIFIER_DEFAULT and UNRESOLVED_INSTANCE_MEMBER_REFERENCE (known gap: not distinguished on the wire).
            "source" -> DartSyntaxHighlighterColors.IDENTIFIER
            // Comments, numbers, plain strings, booleans, and operators are left to DartSyntaxHighlighter (lexer), matching legacy behavior.
            else -> null
        }
    }
}

/**
 * Custom [Lsp4jClient] that:
 * - Intercepts standard `textDocument/publishDiagnostics` notifications to update the Dart Analysis tool window
 *   (`DartProblemsView`) while delegating to [super.publishDiagnostics] for editor highlightings and squiggles.
 * - Handles `window/showMessageRequest` with modal-context awareness (IJPL-265166) and guaranteed
 *   [CompletableFuture] completion on dismissal/expiry, empty actions, or project disposal (IJPL-265167).
 * - Handles custom `dart/textDocument/publishClosingLabels` and `dart/openUri` notifications via [DartLanguageClient].
 */
open class DartLsp4jClient @JvmOverloads constructor(
    private val project: Project,
    handler: LspServerNotificationsHandler,
    private val isModalContext: () -> Boolean = { ModalityState.current() != ModalityState.nonModal() },
    private val browseUri: (String) -> Unit = { BrowserUtil.browse(it) },
) : Lsp4jClient(handler), DartLanguageClient {

    override fun publishDiagnostics(params: PublishDiagnosticsParams) {
        if (project.isDisposed) return
        super.publishDiagnostics(params)
        val diagnostics = params.diagnostics ?: emptyList()
        val errors = DartLspDiagnosticConverter.convertDiagnostics(project, params.uri, diagnostics)
            .filter { it.type != "TODO" }
        val fileInfo = getDartFileInfo(project, params.uri)
        val filePath = if (fileInfo is DartLocalFileInfo) fileInfo.filePath else params.uri
        DartProblemsView.getInstance(project).updateErrorsForFile(filePath, errors)
    }

    override fun publishClosingLabels(params: DartPublishClosingLabelsParams) {
        if (params.uri != null) {
            DartLspClosingLabelsService.getInstance(project).updateClosingLabels(params.uri, params.labels)
        }
    }

    override fun showMessageRequest(params: ShowMessageRequestParams): CompletableFuture<MessageActionItem> {
        if (project.isDisposed) return CompletableFuture.completedFuture(null)

        val message: @NlsSafe String = params.message.orEmpty()
        val actions = params.actions.orEmpty().filterNotNull()
        val future = CompletableFuture<MessageActionItem>()

        // Do not pass project.disposed as invokeLater's expiration condition: if the project disposes before
        // this runnable executes, we still need to complete the future with null so the server does not hang.
        ApplicationManager.getApplication().invokeLater({
            try {
                if (project.isDisposed) {
                    future.complete(null)
                    return@invokeLater
                }

                if (actions.isNotEmpty() && isModalContext()) {
                    val icon = when (params.type) {
                        MessageType.Error -> Messages.getErrorIcon()
                        MessageType.Warning -> Messages.getWarningIcon()
                        else -> Messages.getInformationIcon()
                    }
                    val choice = Messages.showDialog(
                        project,
                        message,
                        DartBundle.message("dart.lsp.message.request.title"),
                        actions.map { it.title.orEmpty() }.toTypedArray(),
                        0,
                        icon,
                    )
                    future.complete(actions.getOrNull(choice))
                    return@invokeLater
                }

                val notificationType = when (params.type) {
                    MessageType.Error -> NotificationType.ERROR
                    MessageType.Warning -> NotificationType.WARNING
                    else -> NotificationType.INFORMATION
                }
                val notification = NotificationGroupManager.getInstance()
                    .getNotificationGroup(NOTIFICATION_GROUP_ID)
                    .createNotification(message, notificationType)

                if (actions.isEmpty()) {
                    notification.notify(project)
                    future.complete(null)
                    return@invokeLater
                }

                for (actionItem in actions) {
                    val actionLabel: @NlsSafe String = actionItem.title.orEmpty()
                    notification.addAction(object : AnAction(actionLabel) {
                        override fun actionPerformed(e: AnActionEvent) {
                            // Complete before expiring so whenExpired does not race ahead with null.
                            future.complete(actionItem)
                            notification.expire()
                        }

                        override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT
                    })
                }
                notification.whenExpired { future.complete(null) }
                notification.notify(project)
            } catch (t: Throwable) {
                future.complete(null)
                throw t
            }
        }, ModalityState.any())

        return future
    }

    override fun openUri(params: DartOpenUriParams) {
        if (project.isDisposed) return
        val uriString = params.uri?.trim()?.takeIf { it.isNotEmpty() } ?: return
        val parsed = try {
            URI(uriString)
        } catch (e: URISyntaxException) {
            LOG.warn("Ignoring malformed dart/openUri notification: $uriString", e)
            return
        }
        val scheme = parsed.scheme?.lowercase(Locale.ROOT)
        if ((scheme != "http" && scheme != "https") || parsed.host.isNullOrBlank()) {
            LOG.warn("Ignoring dart/openUri with unsupported URI: $uriString")
            return
        }
        browseUri(uriString)
    }

    companion object {
        private val LOG = PluginLogger.createLogger(DartLsp4jClient::class.java)
        private const val NOTIFICATION_GROUP_ID = "Dart Analysis Server"
    }
}
