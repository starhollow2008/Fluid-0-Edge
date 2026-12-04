package app.fluid.keyboard

import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicLong

/**
 * Runs suggestions off the IME/UI thread and drops stale or cancelled results.
 *
 * Each request is a snapshot of the IME's own composing token and last session word. The
 * controller reads the opt-in lexicon on its worker thread and never touches an editor connection.
 */
internal class LocalSuggestionController(
    private val engine: LocalSuggestionEngine,
    private val learningStore: KeyboardLearningStore,
    private val callbackExecutor: Executor,
    private val worker: ExecutorService = Executors.newSingleThreadExecutor { task ->
        Thread(task, "fluid-keyboard-suggestions").apply { isDaemon = true }
    },
) : AutoCloseable {
    private val revision = AtomicLong()
    private var activeTask: Future<*>? = null

    @Synchronized
    fun request(
        composing: String,
        previousWord: String?,
        localeTag: String,
        sensitiveEditor: Boolean,
        onResult: (List<KeyboardSuggestion>) -> Unit,
    ) {
        val requestRevision = revision.incrementAndGet()
        activeTask?.cancel(true)
        activeTask = worker.submit {
            val result = if (sensitiveEditor || Thread.currentThread().isInterrupted) {
                emptyList()
            } else {
                val enabled = learningStore.isEnabled()
                val learned = if (enabled && !Thread.currentThread().isInterrupted) {
                    learningStore.list()
                } else {
                    emptyList()
                }
                engine.suggest(
                    composing = composing,
                    previousWord = previousWord,
                    localeTag = localeTag,
                    learnedWords = learned,
                    personalizationEnabled = enabled,
                    sensitiveEditor = sensitiveEditor,
                )
            }

            if (Thread.currentThread().isInterrupted || revision.get() != requestRevision) return@submit
            callbackExecutor.execute {
                if (revision.get() == requestRevision) onResult(result)
            }
        }
    }

    @Synchronized
    fun cancel() {
        revision.incrementAndGet()
        activeTask?.cancel(true)
        activeTask = null
    }

    override fun close() {
        cancel()
        worker.shutdownNow()
    }
}
