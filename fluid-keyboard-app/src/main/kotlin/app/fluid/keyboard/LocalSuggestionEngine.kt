package app.fluid.keyboard

import java.util.Locale
import kotlin.math.abs

internal enum class SuggestionKind {
    COMPLETION,
    CORRECTION,
    NEXT_WORD,
}

internal data class KeyboardSuggestion(
    val text: String,
    val kind: SuggestionKind,
    val score: Int,
)

/**
 * Small deterministic, offline keyboard suggestion engine.
 *
 * It consumes only the IME's current composing token, the last word typed during this keyboard
 * session, and the opt-in word-only lexicon. It never reads editor surroundings, clipboard data,
 * or network/model output. Suggestions are proposals: callers must require an explicit tap before
 * applying a completion or correction.
 */
internal class LocalSuggestionEngine(
    private val maximumSuggestions: Int = DEFAULT_MAXIMUM_SUGGESTIONS,
) {
    init {
        require(maximumSuggestions in 1..MAX_ALLOWED_SUGGESTIONS)
    }

    fun suggest(
        composing: String,
        previousWord: String?,
        localeTag: String,
        learnedWords: List<LearnedWord> = emptyList(),
        personalizationEnabled: Boolean = false,
        sensitiveEditor: Boolean = false,
    ): List<KeyboardSuggestion> {
        if (sensitiveEditor) return emptyList()

        val locale = languageFor(localeTag)
        val personal = if (personalizationEnabled) {
            learnedWords
                .asSequence()
                .mapNotNull { learned ->
                    val normalized = normalizeToken(learned.word) ?: return@mapNotNull null
                    normalized to learned.frequency.coerceAtLeast(0)
                }
                .toMap()
        } else {
            emptyMap()
        }

        val token = normalizeToken(composing)
        if (token.isNullOrEmpty()) {
            return nextWordSuggestions(
                previousWord = previousWord,
                language = locale,
                learnedWords = personal,
            )
        }

        val dictionary = WORDS.getValue(locale)
        val prefixMatches = linkedMapOf<String, Int>()
        dictionary.forEach { (word, frequency) ->
            if (word.startsWith(token) && word != token) {
                prefixMatches[word] = frequency
            }
        }
        personal.forEach { (word, frequency) ->
            if (word.startsWith(token) && word != token) {
                prefixMatches[word] = maxOf(prefixMatches[word] ?: 0, frequency * PERSONAL_FREQUENCY_WEIGHT)
            }
        }

        if (prefixMatches.isNotEmpty()) {
            return prefixMatches
                .map { (word, score) -> KeyboardSuggestion(word, SuggestionKind.COMPLETION, score) }
                .sortedWith(compareByDescending<KeyboardSuggestion> { it.score }.thenBy { it.text })
                .take(maximumSuggestions)
        }

        // Never autocorrect silently. A close dictionary match is surfaced as a tap-to-apply
        // correction, including a single adjacent transposition (e.g. "teh" -> "the").
        val allowedDistance = if (token.length >= 7) 2 else 1
        val corrections = linkedMapOf<String, Pair<Int, Int>>()
        dictionary.forEach { (word, frequency) ->
            val distance = boundedDamerauDistance(token, word, allowedDistance)
            if (distance in 1..allowedDistance) corrections[word] = distance to frequency
        }
        personal.forEach { (word, frequency) ->
            val distance = boundedDamerauDistance(token, word, allowedDistance)
            if (distance in 1..allowedDistance) {
                val old = corrections[word]
                corrections[word] = distance to maxOf(old?.second ?: 0, frequency * PERSONAL_FREQUENCY_WEIGHT)
            }
        }
        return corrections
            .map { (word, rank) ->
                KeyboardSuggestion(
                    text = word,
                    kind = SuggestionKind.CORRECTION,
                    score = rank.second - rank.first * CORRECTION_DISTANCE_PENALTY,
                )
            }
            .sortedWith(
                compareByDescending<KeyboardSuggestion> { it.score }
                    .thenBy { it.text },
            )
            .take(maximumSuggestions)
    }

    private fun nextWordSuggestions(
        previousWord: String?,
        language: String,
        learnedWords: Map<String, Int>,
    ): List<KeyboardSuggestion> {
        val previous = normalizeToken(previousWord.orEmpty())
        val bigrams = if (previous == null) emptyList() else NEXT_WORDS[language]?.get(previous).orEmpty()
        if (bigrams.isNotEmpty()) {
            val learnedRanks = learnedWords
            return bigrams
                .distinct()
                .mapIndexed { index, word ->
                    val personalWeight = learnedRanks[word]?.times(PERSONAL_FREQUENCY_WEIGHT) ?: 0
                    KeyboardSuggestion(
                        text = word,
                        kind = SuggestionKind.NEXT_WORD,
                        score = BIGRAM_BASE_SCORE - index * BIGRAM_POSITION_PENALTY + personalWeight,
                    )
                }
                .sortedWith(compareByDescending<KeyboardSuggestion> { it.score }.thenBy { it.text })
                .take(maximumSuggestions)
        }

        // With no matching phrase context, only surface words the user explicitly opted to learn.
        return learnedWords.entries
            .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
            .take(maximumSuggestions)
            .map { (word, frequency) ->
                KeyboardSuggestion(
                    text = word,
                    kind = SuggestionKind.NEXT_WORD,
                    score = frequency * PERSONAL_FREQUENCY_WEIGHT,
                )
            }
    }

    private fun languageFor(localeTag: String): String =
        Locale.forLanguageTag(localeTag.replace('_', '-')).language.lowercase(Locale.ROOT)
            .takeIf { it in WORDS }
            ?: LANGUAGE_ENGLISH

    private fun normalizeToken(value: String): String? {
        val normalized = value.trim().lowercase(Locale.ROOT)
        if (normalized.isEmpty() || normalized.length > MAX_TOKEN_LENGTH) return null
        if (normalized.any { !it.isLetter() }) return null
        return normalized
    }

    /** Optimal-string-alignment Damerau-Levenshtein distance, bounded for fast rejection. */
    private fun boundedDamerauDistance(left: String, right: String, maximum: Int): Int {
        if (abs(left.length - right.length) > maximum) return maximum + 1
        if (left == right) return 0
        if (left.isEmpty()) return right.length
        if (right.isEmpty()) return left.length

        val rows = left.length + 1
        val columns = right.length + 1
        val distance = Array(rows) { IntArray(columns) }
        for (i in 0 until rows) distance[i][0] = i
        for (j in 0 until columns) distance[0][j] = j

        for (i in 1 until rows) {
            var rowMinimum = Int.MAX_VALUE
            for (j in 1 until columns) {
                val substitutionCost = if (left[i - 1] == right[j - 1]) 0 else 1
                var best = minOf(
                    distance[i - 1][j] + 1,
                    distance[i][j - 1] + 1,
                    distance[i - 1][j - 1] + substitutionCost,
                )
                if (
                    i > 1 && j > 1 &&
                    left[i - 1] == right[j - 2] &&
                    left[i - 2] == right[j - 1]
                ) {
                    best = minOf(best, distance[i - 2][j - 2] + 1)
                }
                distance[i][j] = best
                rowMinimum = minOf(rowMinimum, best)
            }
            if (rowMinimum > maximum) return maximum + 1
        }
        return distance[left.length][right.length].coerceAtMost(maximum + 1)
    }

    private companion object {
        const val DEFAULT_MAXIMUM_SUGGESTIONS = 3
        const val MAX_ALLOWED_SUGGESTIONS = 5
        const val MAX_TOKEN_LENGTH = 40
        const val PERSONAL_FREQUENCY_WEIGHT = 100
        const val BIGRAM_BASE_SCORE = 1_000
        const val BIGRAM_POSITION_PENALTY = 40
        const val CORRECTION_DISTANCE_PENALTY = 500
        const val LANGUAGE_ENGLISH = "en"

        // A compact seed vocabulary provides useful offline candidates immediately. The
        // opt-in personal lexicon expands it without requiring a model or remote service.
        val WORDS = mapOf(
            "en" to linkedMapOf(
                "about" to 80, "again" to 70, "all" to 90, "also" to 85, "and" to 100,
                "are" to 100, "because" to 80, "been" to 75, "best" to 78, "better" to 85,
                "can" to 100, "come" to 82, "could" to 90, "day" to 90, "do" to 100,
                "first" to 80, "for" to 100, "from" to 95, "get" to 95, "give" to 80,
                "go" to 95, "going" to 90, "good" to 100, "great" to 85, "have" to 100,
                "hello" to 85, "help" to 85, "here" to 95, "hey" to 65, "home" to 80,
                "how" to 100, "i" to 100, "idea" to 80, "if" to 90, "in" to 100,
                "into" to 80, "is" to 100, "it" to 100, "just" to 95, "know" to 100,
                "like" to 100, "little" to 75, "look" to 90, "love" to 90, "make" to 95,
                "me" to 100, "more" to 100, "morning" to 75, "much" to 85, "my" to 100,
                "need" to 95, "never" to 75, "new" to 90, "next" to 80, "nice" to 75,
                "night" to 75, "no" to 100, "not" to 100, "now" to 95, "of" to 100,
                "on" to 100, "one" to 95, "only" to 85, "or" to 95, "other" to 90,
                "our" to 90, "out" to 95, "people" to 90, "please" to 90, "pretty" to 70,
                "really" to 95, "right" to 90, "same" to 85, "see" to 95, "should" to 85,
                "so" to 100, "some" to 90, "something" to 80, "still" to 85, "sure" to 85,
                "take" to 90, "than" to 90, "thanks" to 95, "that" to 100, "the" to 100,
                "their" to 90, "them" to 95, "then" to 95, "there" to 100, "these" to 90,
                "they" to 100, "thing" to 90, "think" to 95, "this" to 100, "time" to 100,
                "to" to 100, "today" to 90, "too" to 90, "try" to 80, "up" to 95,
                "use" to 90, "very" to 95, "want" to 100, "was" to 100, "way" to 90,
                "we" to 100, "well" to 95, "were" to 95, "what" to 100, "when" to 100,
                "where" to 95, "which" to 90, "who" to 95, "will" to 100, "with" to 100,
                "work" to 95, "would" to 95, "yes" to 95, "you" to 100, "your" to 100,
                "fluid" to 70,
            ),
            "es" to linkedMapOf(
                "ahora" to 90, "algo" to 85, "allí" to 70, "amigo" to 85, "antes" to 80,
                "aquí" to 85, "bien" to 100, "buenas" to 90, "bueno" to 95, "buenos" to 85,
                "cada" to 80, "casa" to 80, "como" to 95, "cómo" to 90, "con" to 100,
                "cuando" to 90, "cuándo" to 85, "día" to 90, "días" to 85, "donde" to 85,
                "dónde" to 85, "eres" to 95, "es" to 100, "esa" to 90, "eso" to 95,
                "está" to 100, "estás" to 90, "estoy" to 100, "favor" to 90, "fue" to 95,
                "gracias" to 100, "hola" to 100, "hoy" to 95, "la" to 100, "las" to 95,
                "lo" to 100, "los" to 100, "mañana" to 95, "más" to 100, "me" to 100,
                "menos" to 85, "mi" to 100, "muchas" to 85, "muy" to 95, "nada" to 95,
                "necesito" to 85, "no" to 100, "nos" to 90, "nuevo" to 80, "para" to 100,
                "pero" to 100, "por" to 100, "porque" to 95, "puedo" to 95, "que" to 100,
                "qué" to 90, "quiero" to 95, "si" to 100, "sí" to 95, "sobre" to 85,
                "soy" to 90, "también" to 95, "te" to 100, "tengo" to 95, "tiempo" to 90,
                "todo" to 100, "tu" to 100, "tú" to 95, "un" to 100, "una" to 100,
                "uno" to 95, "vamos" to 90, "ver" to 95, "vida" to 90, "y" to 100,
                "ya" to 100, "yo" to 100,
            ),
        )

        val NEXT_WORDS = mapOf(
            "en" to mapOf(
                "good" to listOf("morning", "day", "idea"),
                "hello" to listOf("there", "how", "again"),
                "how" to listOf("are", "do", "is"),
                "i" to listOf("am", "have", "want", "can"),
                "it" to listOf("is", "was", "will"),
                "thanks" to listOf("for", "you"),
                "the" to listOf("same", "best", "first"),
                "this" to listOf("is", "was", "will"),
                "we" to listOf("can", "are", "have"),
                "what" to listOf("is", "do", "about"),
                "you" to listOf("are", "can", "have", "want"),
            ),
            "es" to mapOf(
                "buenas" to listOf("tardes", "noches"),
                "buenos" to listOf("días"),
                "estoy" to listOf("bien", "aquí"),
                "hola" to listOf("qué", "cómo", "buenas"),
                "muchas" to listOf("gracias"),
                "por" to listOf("favor", "qué", "eso"),
                "que" to listOf("no", "sí", "es"),
                "qué" to listOf("tal", "haces", "pasa"),
                "yo" to listOf("soy", "tengo", "quiero", "puedo"),
            ),
        )
    }
}
