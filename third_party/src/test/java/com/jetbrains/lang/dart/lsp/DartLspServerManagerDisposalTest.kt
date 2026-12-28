/*
 * Copyright 2026 The Chromium Authors. All rights reserved.
 * Use of this source code is governed by a BSD-style license that can be
 * found in the LICENSE file.
 */
package com.jetbrains.lang.dart.lsp

import com.intellij.codeInsight.codeVision.CodeVisionHost
import com.intellij.codeInsight.daemon.DaemonCodeAnalyzer
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.serviceIfCreated
import com.intellij.openapi.project.ex.ProjectManagerEx
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.dartlsp.api.LspCommunicationChannel
import com.intellij.platform.dartlsp.api.LspServer
import com.intellij.platform.dartlsp.api.LspServerDescriptor
import com.intellij.platform.dartlsp.api.LspServerManagerListener
import com.intellij.platform.dartlsp.api.LspServerState
import com.intellij.platform.dartlsp.impl.LspServerImpl
import com.intellij.platform.dartlsp.impl.LspServerManagerImpl
import com.intellij.platform.dartlsp.impl.documentSync.LspDocumentSyncManager
import com.intellij.platform.dartlsp.impl.features.highlighting.LspHighlightingApplier
import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.TemporaryDirectory
import com.intellij.testFramework.createTestOpenProjectOptions
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.jetbrains.lang.dart.DartFileType
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Regression tests for IJPL-265559 (#945): disposing a project before LSP UI services exist. */
class DartLspServerManagerDisposalTest : BasePlatformTestCase() {

    fun testDisposeWithRunningServerStopsNormallyWithoutInitializingUiServices() {
        val owned = requireNotNull(
            ProjectManagerEx.getInstanceEx().newProject(
                TemporaryDirectory.generateTemporaryPath("lsp-disposal-project"),
                createTestOpenProjectOptions(false),
            )
        )
        try {
            val manager = LspServerManagerImpl.getInstanceImpl(owned)
            val shutdownObserved = AtomicBoolean(false)
            val descriptor = object : LspServerDescriptor(owned, "Disposal test") {
                override val lsp4jServerClass = DartLanguageServer::class.java
                override val lspCommunicationChannel = LspCommunicationChannel.Socket(0, startProcess = false)
                override fun isSupportedFile(file: VirtualFile) = file.extension == "dart"
            }
            val server = LspServerImpl(
                DartLspServerSupportProvider::class.java,
                descriptor,
                object : LspServerManagerListener {
                    override fun serverStateChanged(lspServer: LspServer) {
                        if (lspServer.state == LspServerState.ShutdownNormally) {
                            shutdownObserved.set(true)
                            assertTrue(owned.isDisposed)
                            // handleServerStop has just run while the service container is still live.
                            assertNull(owned.serviceIfCreated<DaemonCodeAnalyzer>())
                            // Exercise refreshCodeLenses directly while the project is disposing/disposed.
                            LspServerManagerImpl.refreshCodeLenses(owned)
                            assertNull(owned.serviceIfCreated<CodeVisionHost>())
                        }
                    }
                },
            )
            LspServerImpl::class.java.getDeclaredField("state").apply {
                isAccessible = true
                set(server, LspServerState.Running)
            }
            LspDocumentSyncManager::class.java.getDeclaredField("openedFiles").apply {
                isAccessible = true
                @Suppress("UNCHECKED_CAST")
                (get(server.documentSyncManager) as MutableSet<VirtualFile>)
                    .add(LightVirtualFile("main.dart", DartFileType.INSTANCE, "void main() {}"))
            }
            LspServerManagerImpl::class.java.getDeclaredField("lspServers").apply {
                isAccessible = true
                @Suppress("UNCHECKED_CAST")
                (get(manager) as MutableCollection<LspServerImpl>).add(server)
            }

            assertNull(owned.serviceIfCreated<DaemonCodeAnalyzer>())
            assertNull(owned.serviceIfCreated<CodeVisionHost>())
            assertNull(owned.serviceIfCreated<LspHighlightingApplier>())

            // Queue refreshes that will be flushed only after forceCloseProject completes.
            LspServerManagerImpl.refreshInlayHints(owned)
            ApplicationManager.getApplication()
                .executeOnPooledThread { LspServerManagerImpl.refreshCodeLenses(owned) }
                .get(5, TimeUnit.SECONDS)

            ProjectManagerEx.getInstanceEx().forceCloseProject(owned, false)
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()

            assertTrue(owned.isDisposed)
            assertTrue("Expected serverStateChanged(ShutdownNormally) during dispose", shutdownObserved.get())
            assertEquals(LspServerState.ShutdownNormally, server.state)
            assertEquals(0, server.documentSyncManager.openedFileCount)
            assertEmpty(manager.getServersForProvider(DartLspServerSupportProvider::class.java))
        } finally {
            if (!owned.isDisposed) {
                ProjectManagerEx.getInstanceEx().forceCloseProject(owned, false)
            }
        }
    }
}
