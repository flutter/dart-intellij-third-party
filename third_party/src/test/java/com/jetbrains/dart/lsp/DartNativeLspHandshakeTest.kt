/*
 * Copyright 2026 The Chromium Authors. All rights reserved.
 * Use of this source code is governed by a BSD-style license that can be
 * found in the LICENSE file.
 */
package com.jetbrains.dart.lsp

import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.newvfs.impl.VfsRootAccess
import com.intellij.platform.dartlsp.api.LspServerNotificationsHandler
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.jetbrains.lang.dart.lsp.DartLanguageClient
import com.jetbrains.lang.dart.lsp.DartLanguageServer
import com.jetbrains.lang.dart.lsp.DartLsp4jClient
import com.jetbrains.lang.dart.lsp.DartLspServerDescriptor
import com.jetbrains.lang.dart.sdk.DartSdk
import com.jetbrains.lang.dart.util.DartTestUtils
import org.eclipse.lsp4j.InitializeResult
import org.eclipse.lsp4j.InitializedParams
import org.eclipse.lsp4j.WorkspaceFolder
import org.eclipse.lsp4j.jsonrpc.RemoteEndpoint
import org.eclipse.lsp4j.jsonrpc.json.JsonRpcMethod
import org.eclipse.lsp4j.jsonrpc.json.MessageJsonHandler
import org.eclipse.lsp4j.jsonrpc.json.StreamMessageConsumer
import org.eclipse.lsp4j.jsonrpc.json.StreamMessageProducer
import org.eclipse.lsp4j.jsonrpc.services.ServiceEndpoints
import java.io.File
import java.lang.reflect.Proxy
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class DartNativeLspHandshakeTest : BasePlatformTestCase() {

    override fun setUp() {
        super.setUp()
        DartTestUtils.configureDartSdk(module, testRootDisposable, true, false)
    }

    @Suppress("DEPRECATION")
    fun testRealDartLanguageServerInitializeHandshake() {
        val realSdk = requireNotNull(DartSdk.getDartSdk(project)) { "Real Dart SDK must be configured" }

        val tempWorkspace = FileUtil.createTempDirectory("dart-native-lsp-handshake", null, true)
        File(tempWorkspace, "pubspec.yaml").writeText("name: handshake_test\nenvironment:\n  sdk: '>=3.0.0 <4.0.0'\n")
        File(tempWorkspace, "lib").mkdirs()
        File(tempWorkspace, "lib/main.dart").writeText("void main() {}\n")
        VfsRootAccess.allowRootAccess(testRootDisposable, tempWorkspace.absolutePath)
        val workspaceVFile = requireNotNull(LocalFileSystem.getInstance().refreshAndFindFileByIoFile(tempWorkspace))

        val descriptor = DartLspServerDescriptor(project)
        val workspaceUri = descriptor.getFileUri(workspaceVFile)
        val initParams = descriptor.createInitializeParams().apply {
            rootUri = workspaceUri
            rootPath = descriptor.getFilePath(workspaceVFile)
            workspaceFolders = listOf(WorkspaceFolder(workspaceUri, tempWorkspace.name))
        }

        val commandLine = DartLspServerDescriptor.createFullLspCommandLine(
            sdk = realSdk,
            suppressAnalytics = true,
            workDirectory = tempWorkspace.absolutePath,
        )
        val process = commandLine.createProcess()
        val stderr = StringBuffer()
        val stderrThread = thread(isDaemon = true, name = "test-dart-lsp-stderr") {
            try {
                process.errorStream.bufferedReader().useLines { lines ->
                    lines.forEach { stderr.appendLine(it) }
                }
            } catch (_: Throwable) {
                // Process terminated at end of test.
            }
        }
        try {
            val client = createMinimalClient()
            val supportedMethods: MutableMap<String, JsonRpcMethod> =
                LinkedHashMap(ServiceEndpoints.getSupportedMethods(DartLanguageServer::class.java))
            supportedMethods.putAll(ServiceEndpoints.getSupportedMethods(client.javaClass))
            val jsonHandler = MessageJsonHandler(supportedMethods) { it.disableHtmlEscaping() }
            val remoteEndpoint = RemoteEndpoint(
                StreamMessageConsumer(process.outputStream, jsonHandler),
                ServiceEndpoints.toEndpoint(client),
            )
            jsonHandler.methodProvider = remoteEndpoint
            val server = ServiceEndpoints.toServiceObject(remoteEndpoint, DartLanguageServer::class.java)

            val readerThread = thread(isDaemon = true, name = "test-dart-lsp-reader") {
                try {
                    StreamMessageProducer(process.inputStream, jsonHandler).use { it.listen(remoteEndpoint) }
                } catch (_: Throwable) {
                    // Process terminated at end of test.
                }
            }

            val result: InitializeResult = server.initialize(initParams).get(30, TimeUnit.SECONDS)
            val caps = requireNotNull(result.capabilities) { "Server should return capabilities (stderr: $stderr)" }
            assertNotNull("hoverProvider should be advertised", caps.hoverProvider)
            assertNotNull("definitionProvider should be advertised", caps.definitionProvider)
            assertNotNull("implementationProvider should be advertised", caps.implementationProvider)
            assertNotNull("semanticTokensProvider should be advertised", caps.semanticTokensProvider)
            assertNotNull("codeActionProvider should be advertised", caps.codeActionProvider)
            assertNotNull("completionProvider should be advertised", caps.completionProvider)

            server.initialized(InitializedParams())
            server.shutdown().get(10, TimeUnit.SECONDS)
            server.exit()
            assertTrue("dart language-server should exit after shutdown/exit (stderr: $stderr)", process.waitFor(5, TimeUnit.SECONDS))
            readerThread.join(2000)
        } finally {
            if (process.isAlive) {
                process.destroyForcibly()
                process.waitFor(5, TimeUnit.SECONDS)
            }
            stderrThread.join(2000)
        }
    }

    private fun createMinimalClient(): DartLanguageClient {
        val handler = Proxy.newProxyInstance(
            LspServerNotificationsHandler::class.java.classLoader,
            arrayOf(LspServerNotificationsHandler::class.java),
        ) { _, method, _ ->
            when {
                method.name == "configuration" -> CompletableFuture.completedFuture(emptyList<Any?>())
                CompletableFuture::class.java.isAssignableFrom(method.returnType) ->
                    CompletableFuture.completedFuture(null)
                else -> null
            }
        } as LspServerNotificationsHandler
        return DartLsp4jClient(project, handler)
    }
}
