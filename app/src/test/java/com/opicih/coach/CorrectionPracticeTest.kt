package com.opicih.coach

import com.opicih.coach.data.db.DailyLogEntity
import com.opicih.coach.data.db.ErrorPatternEntity
import com.opicih.coach.data.db.PracticeAttemptEntity
import com.opicih.coach.data.db.PracticeMode
import com.opicih.coach.data.prefs.Settings
import com.opicih.coach.data.repo.PracticeRepository
import com.opicih.coach.learning.CorrectionExpressions
import com.opicih.coach.learning.TaskType
import com.opicih.coach.ui.screens.buildHomeState
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneOffset

class CorrectionPracticeTest {
    private val correction = "when I was a kid / take a nap"
    private val expressions = CorrectionExpressions.from(correction)

    @Test fun acceptsEitherWholePhraseAndPreservesArticlesAndTense() {
        assertEquals(expressions.first(), CorrectionExpressions.matched(expressions, "WHEN I WAS A KID, I loved it."))
        assertEquals(expressions.last(), CorrectionExpressions.matched(expressions, "I take a nap."))
        for (text in listOf("", "When I was kid, I took a nap.", "I take a napkin.", "I take a short nap.")) {
            assertNull(CorrectionExpressions.matched(expressions, text))
        }
        assertTrue(CorrectionExpressions.from("동사를 과거형으로 말해 보세요.").isEmpty())
    }

    @Test fun homeCountsOnlyTodaysSavedDrillAnswersThatUsedACorrection() = runBlocking {
        val today = LocalDate.of(2026, 12, 6)
        val midnight = today.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        val note = ErrorPatternEntity(key = "article", category = "GRAMMAR", example = "take nap",
            correction = correction, count = 3, lastSeen = midnight)
        suspend fun answer(text: String, targets: List<String> = expressions): PracticeAttemptEntity {
            val req = PracticeRepository.Request(null, "Home", "What do you do?", "ROUTINE", PracticeMode.BLIND,
                text, "LIVE_STT", null, 5000, null, true, correctionExpressions = targets)
            return PracticeRepository.analyze(req, null).attempt.copy(createdAt = midnight)
        }
        fun status(rows: List<PracticeAttemptEntity>) = buildHomeState(
            today, Settings(), emptyList(), rows, listOf(DailyLogEntity(today.toEpochDay(), attempts = 30)),
            emptyList(), 0, regs = emptyList(), errors = listOf(note), studyZone = ZoneOffset.UTC,
        ).tasks.single { it.task.type == TaskType.CORRECTION }

        val used = answer("When I was a kid, I used to take a nap.")
        val excluded = listOf(answer("I take nap."), answer(""), answer("I take a nap.", emptyList()),
            used.copy(createdAt = midnight - 1), used.copy(metricsJson = "{}"))
        assertEquals(0, status(excluded).completedCount)
        val partial = status(excluded + used)
        assertEquals(1, partial.completedCount)
        assertFalse(partial.done)
        assertTrue(status(excluded + used + answer("I take a nap.") + answer("When I was a kid, I sang.")).done)
    }
}
