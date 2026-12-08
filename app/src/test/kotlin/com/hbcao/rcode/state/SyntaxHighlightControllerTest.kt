package com.hbcao.rcode.state

import com.hbcao.rcode.editor.FakeEditorSession
import com.hbcao.rcode.editor.HighlightRefreshResult
import com.hbcao.rcode.editor.SyntaxLanguage
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Scheduler tests for [SyntaxHighlightController] (T-0020 V4/V5).
 *
 * The fake session counts refreshes and can return an expired (`complete = false`)
 * pass; the worker and the debounce run on the test scheduler.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SyntaxHighlightControllerTest {
    private class Harness(
        val session: FakeEditorSession,
        val controller: SyntaxHighlightController,
        val published: MutableList<Long>,
    )

    /** Runs [block] with a controller whose worker lives in the test scope. */
    private fun controllerTest(block: suspend TestScope.(Harness) -> Unit) =
        runTest {
            val session = FakeEditorSession("fn main() {}\n")
            val published = mutableListOf<Long>()
            val controller =
                SyntaxHighlightController(
                    session = session,
                    scope = this,
                    workerDispatcher = StandardTestDispatcher(testScheduler),
                    debounceMillis = 120,
                    maxDelayMillis = 500,
                    onHighlighted = { version -> published += version },
                    onSessionClosed = { session -> session.close() },
                )
            try {
                block(Harness(session, controller, published))
            } finally {
                controller.cancel()
                advanceUntilIdle()
            }
        }

    @Test
    fun plainTextNeverParses() =
        controllerTest { h ->
            h.controller.onDocumentOpened("README")
            h.controller.onVersionChanged(2)
            advanceUntilIdle()
            assertNull(h.controller.currentLanguage)
            assertEquals(0, h.session.highlightRefreshCalls)
        }

    @Test
    fun openingAKnownFileRefreshesImmediately() =
        controllerTest { h ->
            h.controller.onDocumentOpened("Main.RS")
            assertEquals(SyntaxLanguage.Rust, h.controller.currentLanguage)
            advanceUntilIdle()
            assertEquals(1, h.session.highlightRefreshCalls)
            assertEquals(listOf(h.session.version()), h.published)
        }

    @Test
    fun editsAreDebouncedAndMergedIntoOnePass() =
        controllerTest { h ->
            h.controller.onDocumentOpened("a.kt")
            advanceUntilIdle()
            assertEquals(1, h.session.highlightRefreshCalls)

            h.controller.onVersionChanged(2)
            advanceTimeBy(60)
            h.controller.onVersionChanged(3)
            h.controller.onVersionChanged(4)
            advanceTimeBy(119)
            assertEquals("no pass before the debounce", 1, h.session.highlightRefreshCalls)
            advanceTimeBy(1)
            advanceUntilIdle()
            assertEquals("one merged pass", 2, h.session.highlightRefreshCalls)
        }

    @Test
    fun anExpiredPassIsNotPublishedAndRetriesAreBounded() =
        controllerTest { h ->
            h.session.highlightResult =
                HighlightRefreshResult(
                    version = h.session.version(),
                    spanCount = 0,
                    complete = false,
                    fallbackFull = false,
                    elapsedMillis = 1,
                )
            h.controller.onDocumentOpened("a.rs")
            advanceUntilIdle()
            assertTrue(h.published.isEmpty())
            // Initial pass plus at most the bounded retries; no spinning.
            assertTrue("calls=${h.session.highlightRefreshCalls}", h.session.highlightRefreshCalls in 1..3)
            advanceTimeBy(5_000)
            advanceUntilIdle()
            assertTrue("calls=${h.session.highlightRefreshCalls}", h.session.highlightRefreshCalls <= 3)
        }

    @Test
    fun openingAnotherDocumentDropsPendingWork() =
        controllerTest { h ->
            h.controller.onDocumentOpened("a.rs")
            // No scheduler advance: both immediate requests are conflated.
            h.controller.onDocumentOpened("b.py")
            assertEquals(SyntaxLanguage.Python, h.controller.currentLanguage)
            advanceUntilIdle()
            assertEquals(1, h.session.highlightRefreshCalls)
            assertEquals(SyntaxLanguage.Python, h.session.languageHint)
        }

    @Test
    fun aSaveAsWithTheSameExtensionDoesNotReparse() =
        controllerTest { h ->
            h.controller.onDocumentOpened("a.kt")
            advanceUntilIdle()
            assertEquals(1, h.session.highlightRefreshCalls)
            h.controller.onFileNameChanged("b.kt")
            advanceUntilIdle()
            assertEquals("same language keeps the cache", 1, h.session.highlightRefreshCalls)
            h.controller.onFileNameChanged("b.json")
            advanceUntilIdle()
            assertEquals(2, h.session.highlightRefreshCalls)
            assertEquals(SyntaxLanguage.Json, h.controller.currentLanguage)
        }

    @Test
    fun `switching tabs cancels and releases the old session but keeps it open`() =
        controllerTest { h ->
            val next = FakeEditorSession("print(1)\n")
            h.controller.onDocumentOpened(next, "b.py")
            advanceUntilIdle()

            assertEquals("the old pass must be cancelled", 1, h.session.cancelHighlightCalls)
            assertEquals(
                "a small document keeps its span cache across the switch",
                listOf(true),
                h.session.releaseHighlightCalls,
            )
            assertEquals("a background tab is not closed", 0, h.session.closeCalls)
            assertEquals(SyntaxLanguage.Python, h.controller.currentLanguage)
            assertEquals(1, next.highlightRefreshCalls)
            assertEquals(listOf(next.version()), h.published)
        }

    @Test
    fun `switching away from a large document drops its span cache`() =
        controllerTest { h ->
            val big = FakeEditorSession("a".repeat((1 shl 20) + 1))
            h.controller.onDocumentOpened(big, "big.txt")
            advanceUntilIdle()

            val next = FakeEditorSession("fn main() {}\n")
            h.controller.onDocumentOpened(next, "b.rs")
            advanceUntilIdle()

            assertEquals(listOf(false), big.releaseHighlightCalls)
            assertEquals(0, big.closeCalls)
        }

    @Test
    fun `closing a document drops the cache then closes the session`() =
        controllerTest { h ->
            h.controller.onDocumentOpened("a.rs")
            advanceUntilIdle()
            val version = h.session.version()

            h.controller.onDocumentClosed(h.session)
            advanceUntilIdle()

            assertEquals(listOf(false), h.session.releaseHighlightCalls)
            assertEquals("closing is deferred until after the release", 1, h.session.closeCalls)
            assertNull(h.controller.currentLanguage)
            assertEquals(listOf(version), h.published)
        }

    @Test
    fun cancelStopsTheWorker() =
        controllerTest { h ->
            h.controller.onDocumentOpened("a.rs")
            advanceUntilIdle()
            val calls = h.session.highlightRefreshCalls
            h.controller.cancel()
            h.controller.onVersionChanged(99)
            advanceTimeBy(10_000)
            advanceUntilIdle()
            assertEquals(calls, h.session.highlightRefreshCalls)
        }
}
