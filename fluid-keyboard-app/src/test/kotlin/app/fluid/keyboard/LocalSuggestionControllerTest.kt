package app.fluid.keyboard

import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalSuggestionControllerTest {
    private class FakeStore(
        private val enabled: Boolean,
        private val words: List<LearnedWord> = emptyList(),
    ) : KeyboardLearningStore {
        val reads = AtomicInteger()

        override fun isEnabled(): Boolean {
            reads.incrementAndGet()
            return enabled
        }

        override fun setEnabled(enabled: Boolean) = Unit
        override fun list(): List<LearnedWord> {
            reads.incrementAndGet()
            return words
        }

        override fun remember(word: String, sensitiveEditor: Boolean): Boolean = false
        override fun remove(word: String): Boolean = false
        override fun clear(): Int = 0
    }

    private class QueuedExecutor : Executor {
        private val queue = ConcurrentLinkedQueue<Runnable>()
        val queued = CountDownLatch(1)

        override fun execute(command: Runnable) {
            queue.add(command)
            queued.countDown()
        }

        fun runQueued() {
            while (true) (queue.poll() ?: return).run()
        }
    }

    @Test
    fun `request loads opt in words on worker and returns candidates`() {
        val store = FakeStore(enabled = true, words = listOf(
            LearnedWord("fluid", 12, 1L),
        ))
        val callback = CountDownLatch(1)
        val result = AtomicReference<List<KeyboardSuggestion>>()
        LocalSuggestionController(
            engine = LocalSuggestionEngine(),
            learningStore = store,
            callbackExecutor = Executor { it.run() },
        ).use { controller ->
            controller.request(
                composing = "flu",
                previousWord = null,
                localeTag = "en-US",
                sensitiveEditor = false,
            ) { suggestions ->
                result.set(suggestions)
                callback.countDown()
            }

            assertTrue("Suggestion callback timed out", callback.await(3, TimeUnit.SECONDS))
            assertEquals("fluid", result.get().first().text)
            assertTrue("The opt-in lexicon should be read off the UI request path", store.reads.get() >= 2)
        }
    }

    @Test
    fun `sensitive editor avoids all lexicon reads and returns no candidates`() {
        val store = FakeStore(enabled = true, words = listOf(
            LearnedWord("secret", 50, 1L),
        ))
        val callback = CountDownLatch(1)
        val result = AtomicReference<List<KeyboardSuggestion>>()
        LocalSuggestionController(
            engine = LocalSuggestionEngine(),
            learningStore = store,
            callbackExecutor = Executor { it.run() },
        ).use { controller ->
            controller.request(
                composing = "sec",
                previousWord = null,
                localeTag = "en-US",
                sensitiveEditor = true,
            ) { suggestions ->
                result.set(suggestions)
                callback.countDown()
            }
            assertTrue("Sensitive result callback timed out", callback.await(3, TimeUnit.SECONDS))
            assertTrue(result.get().isEmpty())
            assertEquals("Sensitive requests must not read the personal lexicon", 0, store.reads.get())
        }
    }

    @Test
    fun `cancellation before callback delivery suppresses stale suggestions`() {
        val store = FakeStore(enabled = false)
        val callbacks = QueuedExecutor()
        val callbackCount = AtomicInteger()
        LocalSuggestionController(
            engine = LocalSuggestionEngine(),
            learningStore = store,
            callbackExecutor = callbacks,
        ).use { controller ->
            controller.request(
                composing = "hel",
                previousWord = null,
                localeTag = "en-US",
                sensitiveEditor = false,
            ) {
                callbackCount.incrementAndGet()
            }

            assertTrue("Worker did not enqueue the callback", callbacks.queued.await(3, TimeUnit.SECONDS))
            controller.cancel()
            callbacks.runQueued()
            assertEquals("A cancelled prediction must not update the strip", 0, callbackCount.get())
        }
    }

    @Test
    fun `newer request supersedes the previous callback revision`() {
        val store = FakeStore(enabled = false)
        val callbacks = QueuedExecutor()
        val values = mutableListOf<String>()
        LocalSuggestionController(
            engine = LocalSuggestionEngine(),
            learningStore = store,
            callbackExecutor = callbacks,
        ).use { controller ->
            controller.request(
                composing = "hel",
                previousWord = null,
                localeTag = "en-US",
                sensitiveEditor = false,
            ) { values += it.firstOrNull()?.text.orEmpty() }
            assertTrue("First callback was not queued", callbacks.queued.await(3, TimeUnit.SECONDS))

            controller.request(
                composing = "goo",
                previousWord = null,
                localeTag = "en-US",
                sensitiveEditor = false,
            ) { values += it.firstOrNull()?.text.orEmpty() }
            // Let the second request's callback join the same queue.
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
            while (System.nanoTime() < deadline && callbacks.queued.count > 0L) {
                Thread.sleep(10)
            }
            Thread.sleep(50)
            callbacks.runQueued()
            assertEquals(listOf("good"), values)
        }
    }
}
