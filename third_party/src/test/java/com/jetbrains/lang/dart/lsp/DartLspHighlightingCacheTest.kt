/*
 * Copyright 2026 The Chromium Authors. All rights reserved.
 * Use of this source code is governed by a BSD-style license that can be
 * found in the LICENSE file.
 */
package com.jetbrains.lang.dart.lsp

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Computable
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.dartlsp.impl.features.highlightingCommon.LspCachedHighlighting
import com.intellij.platform.dartlsp.impl.features.highlightingCommon.LspHighlightingCache
import com.intellij.psi.PsiManager
import com.intellij.psi.util.PsiModificationTracker
import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.LoggedErrorProcessor
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.jetbrains.lang.dart.DartFileType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.Range
import org.eclipse.lsp4j.jsonrpc.ResponseErrorException
import org.eclipse.lsp4j.jsonrpc.messages.ResponseError
import org.eclipse.lsp4j.jsonrpc.messages.ResponseErrorCode
import java.util.concurrent.Callable
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * Regression tests for IJPL-265053 (partial backport of IJPL-254103 / 2cd728db):
 * failed, cancelled, or null requests in [LspHighlightingCache] must not surface as
 * uncaught coroutine errors and must release the per-file dedup guard for retries.
 */
class DartLspHighlightingCacheTest : BasePlatformTestCase() {

    fun testResponseErrorIsLoggedAsWarningPreservesSnapshotAndAllowsRetry() {
        val file = LightVirtualFile("main.dart", DartFileType.INSTANCE, "void main() {}")
        val initialModCount = currentPsiModCount()
        val attempts = AtomicInteger()
        val firstJob = AtomicReference<Job>()
        val firstStarted = CountDownLatch(1)
        val responseApplied = CountDownLatch(1)
        val stale = listOf(LspCachedHighlighting(TextRange(0, 4), "stale"))
        val freshRange = Range(Position(0, 5), Position(0, 9))

        val cache = TestHighlightingCache(
            project = project,
            onSend = {
                when (attempts.incrementAndGet()) {
                    1 -> {
                        firstJob.set(currentCoroutineContext().job)
                        firstStarted.countDown()
                        throw ResponseErrorException(
                            ResponseError(ResponseErrorCode.ContentModified, "content modified", null)
                        )
                    }
                    else -> listOf(freshRange to "fresh")
                }
            },
            onApplied = { responseApplied.countDown() },
        )
        cache.seedSnapshot(file, initialModCount - 1, stale)

        val warnings = CopyOnWriteArrayList<String>()
        val errors = CopyOnWriteArrayList<String>()
        withCapturedLogs(warnings, errors) {
            assertEquals(stale, getHighlightingsOnBackground(cache, file))
            awaitLatch(firstStarted, "First request did not start")
            val job = requireNotNull(firstJob.get())
            awaitJobCompleted(job)
            assertFalse("Caught ResponseErrorException should not cancel the job", job.isCancelled)
        }

        assertEmpty(errors)
        assertTrue(
            "Expected warning for failed highlighting request, got: $warnings",
            warnings.any { it.contains("LSP highlighting request failed for main.dart") },
        )
        assertEquals(initialModCount, currentPsiModCount())

        // Prior snapshot remains intact and a second read at the same PSI mod count retries.
        assertEquals(stale, getHighlightingsOnBackground(cache, file))
        awaitLatch(responseApplied, "Retry response was not applied")
        assertEquals(
            listOf(LspCachedHighlighting(TextRange(5, 9), "fresh")),
            getHighlightingsOnBackground(cache, file),
        )
        assertEquals(2, attempts.get())
    }

    fun testCancellationExceptionIsRethrownWithoutWarningAndAllowsRetry() {
        val file = LightVirtualFile("main.dart", DartFileType.INSTANCE, "void main() {}")
        val initialModCount = currentPsiModCount()
        val attempts = AtomicInteger()
        val firstJob = AtomicReference<Job>()
        val firstStarted = CountDownLatch(1)
        val responseApplied = CountDownLatch(1)
        val freshRange = Range(Position(0, 0), Position(0, 4))

        val cache = TestHighlightingCache(
            project = project,
            onSend = {
                when (attempts.incrementAndGet()) {
                    1 -> {
                        firstJob.set(currentCoroutineContext().job)
                        firstStarted.countDown()
                        throw CancellationException("request cancelled")
                    }
                    else -> listOf(freshRange to "fresh")
                }
            },
            onApplied = { responseApplied.countDown() },
        )

        val warnings = CopyOnWriteArrayList<String>()
        val errors = CopyOnWriteArrayList<String>()
        withCapturedLogs(warnings, errors) {
            assertEmpty(getHighlightingsOnBackground(cache, file))
            awaitLatch(firstStarted, "First request did not start")
            val job = requireNotNull(firstJob.get())
            awaitJobCompleted(job)
            assertTrue("CancellationException should be rethrown and cancel the job", job.isCancelled)
        }

        assertEmpty(errors)
        assertFalse(
            "CancellationException should not be logged as a failed request: $warnings",
            warnings.any { it.contains("LSP highlighting request failed for") },
        )
        assertEquals(initialModCount, currentPsiModCount())

        assertEmpty(getHighlightingsOnBackground(cache, file))
        awaitLatch(responseApplied, "Retry response was not applied")
        assertEquals(
            listOf(LspCachedHighlighting(TextRange(0, 4), "fresh")),
            getHighlightingsOnBackground(cache, file),
        )
        assertEquals(2, attempts.get())
    }

    fun testNullResponseReleasesDedupGuardForRetry() {
        val file = LightVirtualFile("main.dart", DartFileType.INSTANCE, "void main() {}")
        val initialModCount = currentPsiModCount()
        val attempts = AtomicInteger()
        val firstJob = AtomicReference<Job>()
        val firstStarted = CountDownLatch(1)
        val responseApplied = CountDownLatch(1)
        val freshRange = Range(Position(0, 0), Position(0, 4))

        val cache = TestHighlightingCache(
            project = project,
            onSend = {
                when (attempts.incrementAndGet()) {
                    1 -> {
                        firstJob.set(currentCoroutineContext().job)
                        firstStarted.countDown()
                        null
                    }
                    else -> listOf(freshRange to "fresh")
                }
            },
            onApplied = { responseApplied.countDown() },
        )

        assertEmpty(getHighlightingsOnBackground(cache, file))
        awaitLatch(firstStarted, "First request did not start")
        awaitJobCompleted(requireNotNull(firstJob.get()))
        assertEquals(initialModCount, currentPsiModCount())

        assertEmpty(getHighlightingsOnBackground(cache, file))
        awaitLatch(responseApplied, "Retry response was not applied")
        assertEquals(
            listOf(LspCachedHighlighting(TextRange(0, 4), "fresh")),
            getHighlightingsOnBackground(cache, file),
        )
        assertEquals(2, attempts.get())
    }

    fun testStaleFailureDoesNotClearNewerInFlightDedupGuard() {
        val file = LightVirtualFile("main.dart", DartFileType.INSTANCE, "void main() {}")
        val firstModCount = currentPsiModCount()
        val attempts = AtomicInteger()
        val firstJob = AtomicReference<Job>()
        val firstStarted = CountDownLatch(1)
        val secondStarted = CountDownLatch(1)
        val firstGate = CompletableDeferred<Unit>()
        val secondGate = CompletableDeferred<Unit>()
        val responseApplied = CountDownLatch(1)
        val freshRange = Range(Position(0, 0), Position(0, 4))

        val cache = TestHighlightingCache(
            project = project,
            onSend = {
                when (attempts.incrementAndGet()) {
                    1 -> {
                        firstJob.set(currentCoroutineContext().job)
                        firstStarted.countDown()
                        firstGate.await()
                        throw ResponseErrorException(
                            ResponseError(ResponseErrorCode.ContentModified, "stale", null)
                        )
                    }
                    else -> {
                        secondStarted.countDown()
                        secondGate.await()
                        listOf(freshRange to "fresh")
                    }
                }
            },
            onApplied = { responseApplied.countDown() },
        )

        try {
            assertEmpty(getHighlightingsOnBackground(cache, file))
            awaitLatch(firstStarted, "First request did not start")

            PsiManager.getInstance(project).dropPsiCaches()
            val secondModCount = currentPsiModCount()
            assertTrue("Expected PSI mod count to advance", secondModCount > firstModCount)

            assertEmpty(getHighlightingsOnBackground(cache, file))
            awaitLatch(secondStarted, "Second request did not start")

            firstGate.complete(Unit)
            awaitJobCompleted(requireNotNull(firstJob.get()))

            assertEquals(secondModCount, pendingModCounts(cache)[file])

            secondGate.complete(Unit)
            awaitLatch(responseApplied, "Second response was not applied")
            assertEquals(
                listOf(LspCachedHighlighting(TextRange(0, 4), "fresh")),
                getHighlightingsOnBackground(cache, file),
            )
            assertEquals(2, attempts.get())
        } finally {
            firstGate.complete(Unit)
            secondGate.complete(Unit)
        }
    }

    private fun currentPsiModCount(): Long =
        PsiModificationTracker.getInstance(project).modificationCount

    private fun getHighlightingsOnBackground(
        cache: TestHighlightingCache,
        file: VirtualFile,
    ): List<LspCachedHighlighting<String>> {
        val future = ApplicationManager.getApplication()
            .executeOnPooledThread(Callable {
                ApplicationManager.getApplication().runReadAction(Computable {
                    cache.getHighlightings(file)
                })
            })
        PlatformTestUtil.waitWithEventsDispatching("getHighlightings did not finish", { future.isDone }, 10)
        return future.get()
    }

    private fun awaitLatch(latch: CountDownLatch, message: String) {
        PlatformTestUtil.waitWithEventsDispatching(message, { latch.count == 0L }, 10)
    }

    private fun awaitJobCompleted(job: Job) {
        PlatformTestUtil.waitWithEventsDispatching(
            "Highlighting request coroutine did not finish",
            { job.isCompleted },
            10,
        )
    }

    private fun withCapturedLogs(
        warnings: MutableList<String>,
        errors: MutableList<String>,
        action: () -> Unit,
    ) {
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
        LoggedErrorProcessor.executeWith<RuntimeException>(processor, action)
    }

    private fun pendingModCounts(cache: LspHighlightingCache<*>): Map<VirtualFile, Long> {
        val field = LspHighlightingCache::class.java.getDeclaredField("fileToPsiModCountWhenRequestSent")
        field.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        return field.get(cache) as Map<VirtualFile, Long>
    }

    private class TestHighlightingCache(
        project: Project,
        private val onSend: suspend (VirtualFile) -> List<Pair<Range, String>>?,
        private val onApplied: suspend (VirtualFile) -> Unit,
    ) : LspHighlightingCache<String>(project) {
        override fun isSupportedForFile(file: VirtualFile): Boolean = true

        override suspend fun sendRequest(file: VirtualFile): List<Pair<Range, String>>? = onSend(file)

        override suspend fun onResponseReceived(file: VirtualFile) = onApplied(file)

        fun seedSnapshot(file: VirtualFile, psiModCount: Long, highlightings: List<LspCachedHighlighting<String>>) {
            applyServerHighlightings(file, psiModCount, highlightings)
        }
    }
}
