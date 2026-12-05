package com.opicih.coach.learning

import com.opicih.coach.analysis.TextNormalizer
import com.opicih.coach.data.db.ErrorPatternEntity

object CorrectionExpressions {
    fun from(correction: String): List<String> = correction.split('/').map(String::trim).filter { phrase ->
        phrase.any { it in 'a'..'z' || it in 'A'..'Z' } &&
            phrase.none { it.isLetter() && it.lowercaseChar() !in 'a'..'z' }
    }.distinct()

    fun topNote(notes: List<ErrorPatternEntity>): ErrorPatternEntity? = notes.asSequence()
        .filter { it.category.equals("GRAMMAR", ignoreCase = true) && from(it.correction).isNotEmpty() }
        .maxWithOrNull(compareBy<ErrorPatternEntity> { it.count }.thenBy { it.lastSeen }.thenBy { it.key })

    fun matched(expressions: List<String>, transcript: String): String? {
        if (expressions.isEmpty() || transcript.isBlank()) return null
        val words = TextNormalizer.words(transcript)
        return expressions.firstOrNull { expression ->
            val target = TextNormalizer.words(expression)
            target.isNotEmpty() && java.util.Collections.indexOfSubList(words, target) >= 0
        }
    }
}
