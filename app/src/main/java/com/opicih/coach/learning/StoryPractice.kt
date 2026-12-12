package com.opicih.coach.learning

import com.opicih.coach.analysis.DiscourseAnalyzer
import com.opicih.coach.analysis.ErrorCounts
import com.opicih.coach.analysis.TextNormalizer
import com.opicih.coach.analysis.VerbatimMarkup
import com.opicih.coach.data.db.QuestionEntity
import com.opicih.coach.data.db.QuestionType
import com.opicih.coach.data.db.ScriptEntity

internal data class StoryFeedback(
    val sentences: Int,
    val pastForms: Int,
    val tenseErrors: Int?,
    val connection: String?,
)

internal object StoryPractice {
    private val past = QuestionType.PAST_EXPERIENCE
    const val ORDER = "Think back to that experience. What happened first, and what did you do next?"
    const val MEMORY = "What part of that experience stands out most to you? Tell me why."
    const val OUTCOME = "How did the experience turn out? Tell me what you remember about the ending."

    /** Linked questions come first. The two neutral prompts work even for a story with no scripts. */
    fun questions(id: String, scripts: List<ScriptEntity>, bank: List<QuestionEntity>): List<String> {
        val linked = scripts.filter { it.type == past && id in StoryMap.storyIdsOf(it) }.map { it.question }
        val alternatives = bank.filter { it.type == past.name }.map { it.text }
        return (linked + listOf(ORDER, OUTCOME, MEMORY) + alternatives)
            .map { it.trim() }.filter { TextNormalizer.normalize(it).isNotBlank() }
            .distinctBy(TextNormalizer::normalize)
    }

    private val sequence = Regex("""\b(first|then|next|after that|later|before|when|at the beginning)\b""", RegexOption.IGNORE_CASE)
    private val outcome = Regex("""\b(finally|in the end|eventually|as a result|ended up|turned out|at last|so|afterwards?)\b""", RegexOption.IGNORE_CASE)
    private val memory = Regex("""\b(remember|stood out|most|because|never forget|memorable)\b""", RegexOption.IGNORE_CASE)
    private val generic = setOf("tell", "describe", "talk", "give", "share", "happen", "experience", "time", "story", "where", "why")

    fun feedback(question: String, raw: String): StoryFeedback {
        val text = VerbatimMarkup.parse(raw).clean
        val discourse = DiscourseAnalyzer.analyze(text)
        val keywords = TextNormalizer.contentLemmas(question).toSet() - generic
        val prompt = TextNormalizer.normalize(question)
        val connection = TextNormalizer.sentences(text).firstOrNull { sentence ->
            val words = TextNormalizer.normalize(sentence)
            if (sentence.endsWith("?") || words.isBlank() || prompt.contains(words) ||
                TextNormalizer.words(sentence).size < 3) return@firstOrNull false
            when (question) {
                ORDER -> sequence.containsMatchIn(sentence)
                OUTCOME -> outcome.containsMatchIn(sentence)
                MEMORY -> memory.containsMatchIn(sentence)
                else -> TextNormalizer.contentLemmas(sentence).any { it in keywords }
            }
        }
        return StoryFeedback(discourse.sentenceCount, discourse.pastCount,
            ErrorCounts.analyze(raw, verbatimSource = false, ai = null).counts.tense, connection)
    }
}
