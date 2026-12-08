package com.hilex.feature.conversation.application

import com.hilex.feature.conversation.application.SessionDirectoryService
import com.hilex.feature.conversation.presentation.SessionRowUi
import com.hilex.feature.conversation.presentation.SessionSearchUiState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class SessionDirectoryServiceTest {
    private fun withDirectory(
        search: (String, () -> Unit) -> SessionSearchUiState,
        action: (SessionDirectoryService, CoroutineScope) -> Unit,
    ) {
        Executors.newFixedThreadPool(2).asCoroutineDispatcher().use { dispatcher ->
            val scope = CoroutineScope(SupervisorJob() + dispatcher)
            try {
                val row = SessionRowUi("session", "title", 1, false, null, null)
                action(SessionDirectoryService(scope, { listOf(row) }, search), scope)
            } finally {
                scope.cancel()
            }
        }
    }

    @Test fun failedRefreshPreservesRowsAndSuccessfulRetryClearsFailure() {
        Executors.newSingleThreadExecutor().asCoroutineDispatcher().use { dispatcher ->
            val scope = CoroutineScope(SupervisorJob() + dispatcher)
            var fail = false
            val expected = listOf(SessionRowUi("session", "title", 1, false, null, null))
            val directory =
                SessionDirectoryService(scope, {
                    if (fail) throw java.io.IOException("storage unavailable")
                    expected
                }, { _, _ -> SessionSearchUiState() })
            try {
                assertEquals(false, directory.hasLoadedRows.value)
                directory.refreshNow()
                assertTrue(directory.hasLoadedRows.value)
                fail = true
                directory.refreshNow()
                assertEquals(expected, directory.sessions.value)
                assertTrue(directory.readFailed.value)
                fail = false
                directory.refreshNow()
                assertEquals(false, directory.readFailed.value)
            } finally {
                scope.cancel()
            }
        }
    }

    @Test fun failedSearchIsNotAnEmptySuccessfulSearchAndCanRetry() {
        var fail = true
        withDirectory({ query, _ ->
            if (fail) throw java.io.IOException("index unavailable")
            SessionSearchUiState(query, truncated = true)
        }) { directory, _ ->
            directory.search("query")
            val failed = runBlocking { withTimeout(5000) { directory.search.first { it.failed } } }
            assertEquals("query", failed.query)
            assertEquals(false, failed.loading)
            fail = false
            directory.search("query")
            val retried = runBlocking { withTimeout(5000) { directory.search.first { it.truncated } } }
            assertEquals(false, retried.failed)
        }
    }

    private fun awaitScans(scope: CoroutineScope) =
        runBlocking {
            withTimeout(5000) {
                scope.coroutineContext[Job]!!
                    .children
                    .toList()
                    .forEach { it.join() }
            }
        }

    @Test fun refreshReadAndPublicationAreSerialized() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val secondStarted = CountDownLatch(1)
        val reads =
            java.util.concurrent.atomic
                .AtomicInteger()
        Executors.newFixedThreadPool(2).asCoroutineDispatcher().use { dispatcher ->
            val scope = CoroutineScope(SupervisorJob() + dispatcher)
            val directory =
                SessionDirectoryService(scope, {
                    val number = reads.incrementAndGet()
                    if (number == 1) {
                        entered.countDown()
                        check(release.await(5, TimeUnit.SECONDS))
                    }
                    listOf(SessionRowUi("session", "title-$number", 1, false, null, null))
                }, { _, _ -> SessionSearchUiState() })
            try {
                val first =
                    java.util.concurrent.CompletableFuture
                        .runAsync { directory.refreshNow() }
                assertTrue(entered.await(5, TimeUnit.SECONDS))
                val second =
                    java.util.concurrent.CompletableFuture.runAsync {
                        secondStarted.countDown()
                        directory.refreshNow()
                    }
                assertTrue(secondStarted.await(5, TimeUnit.SECONDS))
                assertEquals(1, reads.get())
                release.countDown()
                first.get(5, TimeUnit.SECONDS)
                second.get(5, TimeUnit.SECONDS)
                assertEquals(
                    "title-2",
                    directory.sessions.value
                        .single()
                        .title,
                )
            } finally {
                release.countDown()
                scope.cancel()
            }
        }
    }

    @Test fun typedQueryIsImmediateAndResultKeepsTheBoundedSearchScope() {
        val searched = mutableListOf<String>()
        withDirectory({ query, check ->
            check()
            searched.add(query)
            SessionSearchUiState(query.trim(), truncated = true)
        }) { directory, _ ->
            directory.refreshNow()
            assertEquals(
                "session",
                directory.sessions.value
                    .single()
                    .id,
            )
            directory.search("  exact input  ")
            assertEquals("  exact input  ", directory.search.value.query)
            assertTrue(
                directory.search.value.hits
                    .isEmpty(),
            )
            val result = runBlocking { withTimeout(5000) { directory.search.first { it.truncated } } }
            assertEquals(listOf("  exact input  "), searched)
            assertEquals("  exact input  ", result.query)
            assertTrue(result.truncated)
            directory.search(" \n ")
            assertEquals(SessionSearchUiState(), directory.search.value)
        }
    }

    @Test fun cancelledNonCooperativeScanCannotOverwriteANewerResult() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val exited = CountDownLatch(1)
        withDirectory({ query, _ ->
            if (query == "old") {
                entered.countDown()
                assertTrue(release.await(5, TimeUnit.SECONDS))
                exited.countDown()
            }
            SessionSearchUiState(query, truncated = true)
        }) { directory, scope ->
            try {
                directory.search("old")
                assertTrue(entered.await(5, TimeUnit.SECONDS))
                directory.search("new")
                runBlocking {
                    withTimeout(
                        5000,
                    ) { directory.search.first { it.query == "new" && it.truncated } }
                }
                release.countDown()
                assertTrue(exited.await(5, TimeUnit.SECONDS))
                awaitScans(scope)
                assertEquals("new", directory.search.value.query)
            } finally {
                release.countDown()
            }
        }
    }

    @Test fun clearCancelsAnInFlightScanWithoutDiscardingDirectoryRows() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        withDirectory({ query, check ->
            entered.countDown()
            assertTrue(release.await(5, TimeUnit.SECONDS))
            check()
            SessionSearchUiState(query, truncated = true)
        }) { directory, scope ->
            try {
                directory.refreshNow()
                directory.search("old")
                assertTrue(entered.await(5, TimeUnit.SECONDS))
                directory.clearSearch()
                release.countDown()
                awaitScans(scope)
                assertEquals(SessionSearchUiState(), directory.search.value)
                assertEquals(
                    "session",
                    directory.sessions.value
                        .single()
                        .id,
                )
            } finally {
                release.countDown()
            }
        }
    }
}
