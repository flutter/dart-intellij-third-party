/*
 * Copyright 2026 The Chromium Authors. All rights reserved.
 * Use of this source code is governed by a BSD-style license that can be
 * found in the LICENSE file.
 */
package com.jetbrains.lang.dart.lsp

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.components.serviceIfCreated
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Computable
import com.intellij.platform.dartlsp.api.Lsp4jServer
import com.intellij.platform.dartlsp.api.LspServer
import com.intellij.platform.dartlsp.api.LspServerManager
import com.intellij.platform.dartlsp.api.LspServerState
import com.intellij.platform.dartlsp.api.ensureServerStarted
import com.intellij.platform.dartlsp.api.stopServers
import com.intellij.util.concurrency.AppExecutorUtil
import com.jetbrains.lang.dart.analyzer.DartAnalysisServerService
import com.jetbrains.lang.dart.ide.actions.DartPubActionBase
import com.jetbrains.lang.dart.ide.errorTreeView.DartProblemsView
import com.jetbrains.lang.dart.sdk.DartSdk
import com.jetbrains.lang.dart.sdk.DartSdkLibUtil
import org.eclipse.lsp4j.Location
import org.eclipse.lsp4j.TextDocumentPositionParams
import org.eclipse.lsp4j.jsonrpc.services.JsonNotification
import org.eclipse.lsp4j.jsonrpc.services.JsonRequest
import org.eclipse.lsp4j.services.LanguageClient
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.CompletableFuture

/**
 * Custom Language Server interface for Dart to support custom LSP requests.
 */
interface DartLanguageServer : Lsp4jServer {
    /** The single effective superclass, overridden member or super constructor, if any. */
    @JsonRequest("dart/textDocument/super")
    fun getSuper(params: TextDocumentPositionParams): CompletableFuture<Location?>

    /**
     * Returns the port of the diagnostic server.
     */
    @JsonRequest("dart/diagnosticServer")
    fun diagnosticServer(): CompletableFuture<DiagnosticServerResult>

    /**
     * Connects the analysis server to the Dart Tooling Daemon (DTD) at the given URI.
     */
    @JsonRequest("dart/connectToDtd")
    fun connectToDtd(params: ConnectToDtdParams): CompletableFuture<Any>
	
	/**
     * Forces re-reading of all potentially changed files, clearing of caches, and re-analysis of everything.
     */
    @JsonRequest("dart/reanalyze")
    fun reanalyze(): CompletableFuture<Any>
}

/**
 * Custom Language Client interface for Dart to support custom LSP notifications from the server.
 */
interface DartLanguageClient : LanguageClient {
    @JsonNotification("dart/textDocument/publishClosingLabels")
    fun publishClosingLabels(params: DartPublishClosingLabelsParams)

    @JsonNotification("dart/openUri")
    fun openUri(params: DartOpenUriParams)
}

data class DartOpenUriParams(
    val uri: String? = null
)

data class DiagnosticServerResult(
    val port: Int
)

data class ConnectToDtdParams(
    val uri: String
)

object DartLspService {
    private val connectedDtdUriByServer: MutableMap<LspServer, String> =
        Collections.synchronizedMap(WeakHashMap())

    @JvmStatic
    fun isServerRunning(project: Project): Boolean {
        if (project.isDisposed) return false
        return LspServerManager.getInstance(project)
            .getServersForProvider(DartLspServerSupportProvider::class.java)
            .any { it.state == LspServerState.Running }
    }

    @JvmStatic
    fun canStartServer(project: Project): Boolean {
        if (project.isDisposed || project.isDefault) return false
        if (!DartFullLspMode.isEnabled()) return false
        if (DartPubActionBase.isInProgress) return false
        return hasDartSupport(project)
    }

    private fun hasDartSupport(project: Project): Boolean =
        ApplicationManager.getApplication().runReadAction(Computable {
            if (project.isDisposed) return@Computable false
            DartSdk.getDartSdk(project) ?: return@Computable false
            ModuleManager.getInstance(project).modules.any { DartSdkLibUtil.isDartSdkEnabled(it) }
        })

    @JvmStatic
    fun ensureServerStarted(project: Project) {
        if (!canStartServer(project)) return
        LspServerManager.getInstance(project)
            .ensureServerStarted<DartLspServerSupportProvider>(DartLspServerDescriptor(project))
    }

    @JvmStatic
    fun stopServer(project: Project) {
        if (project.isDisposed) return
        project.serviceIfCreated<LspServerManager>()?.stopServers<DartLspServerSupportProvider>()
    }

    @JvmStatic
    fun restartServer(project: Project) {
        if (project.isDisposed || project.isDefault) return
        val manager = LspServerManager.getInstance(project)
        manager.stopServers<DartLspServerSupportProvider>()
        // Reset state before starting the replacement in case the old server's async shutdown finishes late.
        project.serviceIfCreated<DartLspConfigurationSync>()?.serverStopped()
        if (DartFullLspMode.isEnabled() && project.isOpen && project.serviceIfCreated<DartProblemsView>() != null) {
            ApplicationManager.getApplication().invokeLater({
                if (!project.isDisposed && !isServerRunning(project)) {
                    project.serviceIfCreated<DartProblemsView>()?.clearAll()
                }
            }, ModalityState.nonModal(), project.disposed)
        }
        if (canStartServer(project)) {
            manager.ensureServerStarted<DartLspServerSupportProvider>(DartLspServerDescriptor(project))
        }
    }

    /**
     * Reconciles the native Full LSP server after Dart module roots, excluded folders, or SDK settings change.
     */
    @JvmStatic
    fun onWorkspaceOrSdkChanged(project: Project) {
        if (project.isDisposed || project.isDefault || !DartFullLspMode.isEnabled()) return
        AppExecutorUtil.getAppExecutorService().execute {
            reconcileServer(project)
        }
    }

    internal fun reconcileServer(project: Project) {
        if (project.isDisposed || project.isDefault || !DartFullLspMode.isEnabled()) return
        // Check hasDartSupport rather than canStartServer so an in-progress pub action does not stop a running server.
        if (!hasDartSupport(project)) {
            stopServer(project)
            return
        }

        val existingServers = LspServerManager.getInstance(project)
            .getServersForProvider(DartLspServerSupportProvider::class.java)
        if (existingServers.isEmpty()) {
            ensureServerStarted(project)
            return
        }

        if (needsRestart(project, existingServers)) {
            restartServer(project)
        } else {
            DartLspConfigurationSync.getInstance(project).pushConfigurationIfChanged()
        }
    }

    private fun needsRestart(project: Project, existingServers: Collection<LspServer>): Boolean {
        val expectedRoots = DartLspServerDescriptor.computeRoots(project).toList()
        val currentSdk = ApplicationManager.getApplication().runReadAction(Computable<DartSdk?> {
            if (project.isDisposed) null else DartSdk.getDartSdk(project)
        })
        return existingServers.any { server ->
            val descriptor = server.descriptor as? DartLspServerDescriptor
            server.state == LspServerState.ShutdownUnexpectedly ||
                descriptor == null ||
                !descriptor.isFullLsp ||
                descriptor.roots.toList() != expectedRoots ||
                descriptor.sdkHomePath != currentSdk?.homePath ||
                descriptor.sdkVersion != currentSdk?.version
        }
    }

    @JvmStatic
    fun getDiagnosticServerPort(project: Project): CompletableFuture<Int?> {
        return sendRequestAsync(project) {
            (it as DartLanguageServer).diagnosticServer()
        }.thenApply { it?.port }
    }
    @JvmStatic
    fun connectToDtd(project: Project, uri: String): CompletableFuture<Any?> {
        return CompletableFuture.supplyAsync({
            if (project.isDisposed) return@supplyAsync null
            // Connection to DTD is used for server-initiated edits (workspace/applyEdit), which require Dart 3.8+.
            val sdk = DartSdk.getDartSdk(project) ?: return@supplyAsync null
            if (!DartAnalysisServerService.isDartSdkVersionSufficientForWorkspaceApplyEdits(sdk.version)) {
                return@supplyAsync null
            }
            val server = LspServerManager.getInstance(project)
                .getServersForProvider(DartLspServerSupportProvider::class.java)
                .firstOrNull { it.state == LspServerState.Running } ?: return@supplyAsync null
            synchronized(connectedDtdUriByServer) {
                if (connectedDtdUriByServer[server] == uri) {
                    return@supplyAsync null
                }
                connectedDtdUriByServer[server] = uri
            }
            var dispatched = false
            try {
                var result: Any? = null
                ProgressManager.getInstance().executeNonCancelableSection {
                    var requestStarted = false
                    result = server.sendRequestSync { lspServer ->
                        val future = (lspServer as DartLanguageServer).connectToDtd(ConnectToDtdParams(uri))
                            .whenComplete { _, error ->
                                if (error != null) {
                                    evictConnectedDtdUri(server, uri)
                                }
                            }
                        requestStarted = true
                        future
                    }
                    dispatched = requestStarted
                }
                result
            } finally {
                if (!dispatched) {
                    evictConnectedDtdUri(server, uri)
                }
            }
        }, AppExecutorUtil.getAppExecutorService())
    }

    private fun evictConnectedDtdUri(server: LspServer, uri: String) {
        connectedDtdUriByServer.remove(server, uri)
    }

    @JvmStatic
    fun reanalyze(project: Project): CompletableFuture<Boolean> {
        return sendRequestAsync(project) {
            (it as DartLanguageServer).reanalyze().thenApply { true }
        }.thenApply { it == true }
    }

    private fun <T> sendRequestAsync(
        project: Project,
        request: (Lsp4jServer) -> CompletableFuture<T>,
    ) : CompletableFuture<T?> {
        return CompletableFuture.supplyAsync ({
            if (project.isDisposed) return@supplyAsync null
            val server = LspServerManager.getInstance(project)
                .getServersForProvider(DartLspServerSupportProvider::class.java)
                .firstOrNull { it.state == LspServerState.Running } ?: return@supplyAsync null
            var result: T? = null
            ProgressManager.getInstance().executeNonCancelableSection {
                result = server.sendRequestSync(lsp4jSender = request)
            }
            result
        }, AppExecutorUtil.getAppExecutorService())
    }
}
