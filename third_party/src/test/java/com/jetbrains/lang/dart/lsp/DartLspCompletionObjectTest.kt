/*
 * Copyright 2026 The Chromium Authors. All rights reserved.
 * Use of this source code is governed by a BSD-style license that can be
 * found in the LICENSE file.
 */
package com.jetbrains.lang.dart.lsp

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.backend.documentation.DocumentationData
import com.intellij.platform.backend.documentation.impl.computeDocumentationAsync
import com.intellij.platform.dartlsp.api.Lsp4jServer
import com.intellij.platform.dartlsp.api.LspCommunicationChannel
import com.intellij.platform.dartlsp.api.LspServerDescriptor
import com.intellij.platform.dartlsp.api.LspServerManagerListener
import com.intellij.platform.dartlsp.api.LspServerState
import com.intellij.platform.dartlsp.impl.LspServerImpl
import com.intellij.platform.dartlsp.impl.connector.Lsp4jServerConnector
import com.intellij.platform.dartlsp.impl.features.completion.LspCompletionObject
import com.intellij.testFramework.LoggedErrorProcessor
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import org.eclipse.lsp4j.CompletionItem
import org.eclipse.lsp4j.CompletionOptions
import org.eclipse.lsp4j.InitializeResult
import org.eclipse.lsp4j.ServerCapabilities
import org.eclipse.lsp4j.jsonrpc.ResponseErrorException
import org.eclipse.lsp4j.jsonrpc.messages.ResponseError
import org.eclipse.lsp4j.jsonrpc.messages.ResponseErrorCode
import org.eclipse.lsp4j.services.TextDocumentService
import java.io.InputStream
import java.io.OutputStream
import java.lang.reflect.Proxy
import java.util.concurrent.Callable
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/**
 * Regression tests for IJPL-265053: failed `completionItem/resolve` requests in
 * [LspCompletionObject] must not escape as uncaught coroutine errors, must rethrow
 * cancellation, and must leave the item unresolved so a later call can retry.
 */
class DartLspCompletionObjectTest : BasePlatformTestCase() {

    fun testResolveContentModifiedAndRequestCancelledAreCaughtWithoutWarningAndAllowRetry() {
        val attempts = AtomicInteger()
        val initial = CompletionItem("myItem")
        val resolved = CompletionItem("ignoredNewLabel").apply { detail = "Auto import from 'dart:io'" }

        withFakeServer({
            when (attempts.incrementAndGet()) {
                1 -> failedFuture(ResponseErrorCode.ContentModified, "content modified")
                2 -> failedFuture(ResponseErrorCode.RequestCancelled, "request cancelled")
                else -> CompletableFuture.completedFuture(resolved)
            }
        }) { server ->
            val semaphore = Semaphore(1)
            val completionObject = LspCompletionObject(server, semaphore, initial)
            val warnings = CopyOnWriteArrayList<String>()
            val errors = CopyOnWriteArrayList<String>()

            withCapturedLogs(warnings, errors) {
                runSuspendOnBackground { completionObject.resolveCompletionItem() }.getOrThrow()
                assertSame(initial, completionObject.completionItem)
                assertEquals(1, semaphore.availablePermits)

                runSuspendOnBackground { completionObject.resolveCompletionItem() }.getOrThrow()
                assertSame(initial, completionObject.completionItem)
                assertEquals(1, semaphore.availablePermits)
            }

            assertEmpty(errors)
            assertFalse(
                "Stale or cancelled resolve should not log a warning: $warnings",
                warnings.any { it.contains("completionItem/resolve") },
            )

            runSuspendOnBackground { completionObject.resolveCompletionItem() }.getOrThrow()
            assertEquals("myItem", completionObject.completionItem.label)
            assertEquals("Auto import from 'dart:io'", completionObject.completionItem.detail)
            assertEquals(3, attempts.get())
        }
    }

    fun testResolveServerErrorLogsWarningFallsBackAndAllowsRetry() {
        val attempts = AtomicInteger()
        val initial = CompletionItem("myItem")
        val resolved = CompletionItem("myItem").apply { detail = "resolved detail" }

        withFakeServer({
            when (attempts.incrementAndGet()) {
                1 -> failedFuture(ResponseErrorCode.InternalError, "internal error")
                else -> CompletableFuture.completedFuture(resolved)
            }
        }) { server ->
            val completionObject = LspCompletionObject(server, Semaphore(2), initial)
            val warnings = CopyOnWriteArrayList<String>()
            val errors = CopyOnWriteArrayList<String>()

            withCapturedLogs(warnings, errors) {
                runSuspendOnBackground { completionObject.resolveCompletionItem() }.getOrThrow()
            }

            assertEmpty(errors)
            assertTrue(
                "Expected warning for failed resolve request, got: $warnings",
                warnings.any { it.contains("LSP completionItem/resolve request failed") },
            )
            assertSame(initial, completionObject.completionItem)

            runSuspendOnBackground { completionObject.resolveCompletionItem() }.getOrThrow()
            assertEquals("resolved detail", completionObject.completionItem.detail)
            assertEquals(2, attempts.get())
        }
    }

    fun testResolveCancellationExceptionIsRethrownWithoutWarningAndAllowsRetry() {
        val attempts = AtomicInteger()
        val initial = CompletionItem("myItem")
        val resolved = CompletionItem("myItem").apply { detail = "resolved detail" }

        withFakeServer({
            when (attempts.incrementAndGet()) {
                1 -> CompletableFuture.failedFuture(CancellationException("cancelled"))
                else -> CompletableFuture.completedFuture(resolved)
            }
        }) { server ->
            val completionObject = LspCompletionObject(server, Semaphore(1), initial)
            val warnings = CopyOnWriteArrayList<String>()
            val errors = CopyOnWriteArrayList<String>()

            val firstResult = withCapturedLogs(warnings, errors) {
                runSuspendOnBackground { completionObject.resolveCompletionItem() }
            }

            assertTrue(
                "Expected CancellationException, got: ${firstResult.exceptionOrNull()}",
                firstResult.exceptionOrNull() is CancellationException,
            )
            assertEmpty(errors)
            assertFalse(
                "CancellationException should not log a warning: $warnings",
                warnings.any { it.contains("completionItem/resolve") },
            )
            assertSame(initial, completionObject.completionItem)

            runSuspendOnBackground { completionObject.resolveCompletionItem() }.getOrThrow()
            assertEquals("resolved detail", completionObject.completionItem.detail)
            assertEquals(2, attempts.get())
        }
    }

    fun testResolveNullResponseCachesInitialItem() {
        val attempts = AtomicInteger()
        val initial = CompletionItem("myItem")

        withFakeServer({
            attempts.incrementAndGet()
            CompletableFuture.completedFuture(null)
        }) { server ->
            val completionObject = LspCompletionObject(server, Semaphore(2), initial)

            runSuspendOnBackground { completionObject.resolveCompletionItem() }.getOrThrow()
            runSuspendOnBackground { completionObject.resolveCompletionItem() }.getOrThrow()

            assertSame(initial, completionObject.completionItem)
            assertEquals(1, attempts.get())
        }
    }

    fun testComputeDocumentationCatchesErrorsAndAllowsRetry() {
        val attempts = AtomicInteger()
        val initial = CompletionItem("myItem")
        val resolved = CompletionItem("myItem").apply { setDocumentation("Helpful docs") }

        withFakeServer({
            when (attempts.incrementAndGet()) {
                1 -> failedFuture(ResponseErrorCode.ContentModified, "content modified")
                2 -> failedFuture(ResponseErrorCode.InternalError, "internal error")
                else -> CompletableFuture.completedFuture(resolved)
            }
        }) { server ->
            val completionObject = LspCompletionObject(server, Semaphore(2), initial)
            val warnings = CopyOnWriteArrayList<String>()
            val errors = CopyOnWriteArrayList<String>()

            withCapturedLogs(warnings, errors) {
                val firstDoc = computeDoc(completionObject).getOrThrow()
                assertNull(firstDoc)
                assertFalse(
                    "ContentModified should not log a warning: $warnings",
                    warnings.any { it.contains("completionItem/resolve") },
                )

                val secondDoc = computeDoc(completionObject).getOrThrow()
                assertNull(secondDoc)
                assertTrue(
                    "Expected warning for InternalError, got: $warnings",
                    warnings.any { it.contains("LSP completionItem/resolve request failed") },
                )
            }

            assertEmpty(errors)
            assertSame(initial, completionObject.completionItem)

            val thirdDoc = requireNotNull(computeDoc(completionObject).getOrThrow())
            assertTrue("Expected resolved docs in HTML, got: ${thirdDoc.html}", thirdDoc.html.contains("Helpful docs"))
            assertEquals(3, attempts.get())
        }
    }

    fun testComputeDocumentationRethrowsCancellationException() {
        val initial = CompletionItem("myItem")

        withFakeServer({
            CompletableFuture.failedFuture(CancellationException("cancelled"))
        }) { server ->
            val completionObject = LspCompletionObject(server, Semaphore(2), initial)
            val warnings = CopyOnWriteArrayList<String>()
            val errors = CopyOnWriteArrayList<String>()

            val result = withCapturedLogs(warnings, errors) {
                computeDoc(completionObject)
            }

            assertTrue(
                "Expected CancellationException, got: ${result.exceptionOrNull()}",
                result.exceptionOrNull() is CancellationException,
            )
            assertEmpty(errors)
            assertFalse(
                "CancellationException should not log a warning: $warnings",
                warnings.any { it.contains("completionItem/resolve") },
            )
            assertSame(initial, completionObject.completionItem)
        }
    }

    private fun computeDoc(completionObject: LspCompletionObject): Result<DocumentationData?> =
        runSuspendOnBackground {
            computeDocumentationAsync(completionObject.createPointer()).await()
        }

    private fun failedFuture(code: ResponseErrorCode, message: String): CompletableFuture<CompletionItem?> =
        CompletableFuture.failedFuture(ResponseErrorException(ResponseError(code, message, null)))

    private fun withFakeServer(
        onResolve: (CompletionItem) -> CompletableFuture<CompletionItem?>,
        block: (LspServerImpl) -> Unit,
    ) {
        val descriptor = object : LspServerDescriptor(project, "Completion resolve test") {
            override val lsp4jServerClass = DartLanguageServer::class.java
            override val lspCommunicationChannel = LspCommunicationChannel.Socket(0, startProcess = false)
            override fun isSupportedFile(file: VirtualFile) = file.extension == "dart"
        }
        val server = LspServerImpl(
            DartLspServerSupportProvider::class.java,
            descriptor,
            object : LspServerManagerListener {},
        )
        val textDocumentService = Proxy.newProxyInstance(
            TextDocumentService::class.java.classLoader,
            arrayOf(TextDocumentService::class.java),
        ) { _, method, args ->
            if (method.name == "resolveCompletionItem") {
                onResolve(args[0] as CompletionItem)
            } else {
                null
            }
        } as TextDocumentService
        val lsp4jServer = Proxy.newProxyInstance(
            Lsp4jServer::class.java.classLoader,
            arrayOf(Lsp4jServer::class.java),
        ) { _, method, _ ->
            if (method.name == "getTextDocumentService") textDocumentService else null
        } as Lsp4jServer
        val connector = object : Lsp4jServerConnector(server) {
            override val ideToServerStream: OutputStream = OutputStream.nullOutputStream()
            override val serverToIdeStream: InputStream = InputStream.nullOutputStream()
            override fun prepareConnect() = Unit
            override fun isConnectionAlive(): Boolean = true
            override fun disconnect() = Unit
        }.apply {
            this.lsp4jServer = lsp4jServer
        }
        val capabilities = ServerCapabilities().apply {
            completionProvider = CompletionOptions().apply { resolveProvider = true }
        }
        setServerField(server, "lsp4jServerConnector", connector)
        setServerField(server, "initializeResult", InitializeResult(capabilities))
        setServerField(server, "state", LspServerState.Running)

        try {
            block(server)
        } finally {
            server.requestExecutor.shutdownNow()
        }
    }

    private fun setServerField(server: LspServerImpl, name: String, value: Any) {
        LspServerImpl::class.java.getDeclaredField(name).apply {
            isAccessible = true
            set(server, value)
        }
    }

    private fun <T> runSuspendOnBackground(block: suspend CoroutineScope.() -> T): Result<T> {
        val future = ApplicationManager.getApplication().executeOnPooledThread(Callable {
            runCatching {
                runBlocking { block() }
            }
        })
        PlatformTestUtil.waitWithEventsDispatching("Suspend call did not finish", { future.isDone }, 10)
        return future.get()
    }

    private fun <T> withCapturedLogs(
        warnings: MutableList<String>,
        errors: MutableList<String>,
        action: () -> T,
    ): T {
        val processor = object : LoggedErrorProcessor() {
            override fun processWarn(category: String, message: String, t: Throwable?): Boolean {
                warnings.add(message)
                return true
            }

            override fun processError(
                category: String,
                message: String,
                details: Array<out String>,
                t: Throwable?,
            ): Set<Action> {
                errors.add(message)
                return Action.ALL
            }
        }
        var result: Result<T>? = null
        LoggedErrorProcessor.executeWith<RuntimeException>(processor) {
            result = runCatching(action)
        }
        return requireNotNull(result).getOrThrow()
    }
}
