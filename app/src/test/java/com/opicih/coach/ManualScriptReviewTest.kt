package com.opicih.coach

import com.opicih.coach.data.db.DailyLogEntity
import com.opicih.coach.data.db.PracticeMode
import com.opicih.coach.data.db.ScriptEntity
import com.opicih.coach.data.prefs.Settings
import com.opicih.coach.data.repo.AttemptMetrics
import com.opicih.coach.data.repo.ExamRepository
import com.opicih.coach.data.repo.PracticeRepository
import com.opicih.coach.learning.ProgressCalculator
import com.opicih.coach.ui.screens.buildHomeState
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate

class ManualScriptReviewTest {
    private val today = LocalDate.of(2026, 12, 12)
    private val day = today.toEpochDay()
    private val script = ScriptEntity(id = 7, topic = "Trip", title = "Train", question = "What happened?",
        original = "I missed my train. I took a bus instead.", dueEpochDay = day)
    private val request = PracticeRepository.Request(
        script = script, topic = script.topic, question = script.question, questionType = script.questionType,
        mode = PracticeMode.READ_LISTEN, transcript = "I missed my train.", captureMode = "LIVE_STT",
        audioPath = null, durationMs = 2000, pauses = null, transcriptFromDeviceStt = true, manualReview = true,
    )

    @Test fun partialAnswersStayDueUntilConfirmationEvenAfterThreeAttempts() = runBlocking {
        val results = List(3) { PracticeRepository.analyze(request, null) }
        val log = DailyLogEntity(day, attempts = 3)
        val attempts = results.map { it.attempt }
        fun remaining(s: ScriptEntity) = buildHomeState(today, Settings(), listOf(s), attempts,
            listOf(log), emptyList(), 0).reviewIds
        results.forEach { result ->
            assertEquals(false, AttemptMetrics.from(result.attempt)?.reviewCompleted)
            assertNull(PracticeRepository.scriptProgress(request, result.feedback, result.metrics, day, null))
        }
        assertEquals(listOf(script.id), remaining(script))
        val last = results.last()
        val updated = checkNotNull(PracticeRepository.scriptProgress(request, last.feedback,
            last.metrics.copy(reviewCompleted = true), day, null))
        val now = today.atStartOfDay(ExamRepository.KST).toInstant().toEpochMilli()
        assertEquals(emptyList<Long>(), remaining(updated.copy(lastReviewedAt = now)))
        assertEquals(1, ProgressCalculator.withoutAttempt(log.copy(scriptsReviewed = 1), attempts.first()).scriptsReviewed)
    }

    @Test fun changingReviewModeStillRequiresConfirmationButOrdinaryPracticeIsUnchanged() = runBlocking {
        for (mode in listOf(PracticeMode.KEYWORD, PracticeMode.BLIND)) {
            val review = request.copy(mode = mode, transcript = script.original)
            val result = PracticeRepository.analyze(review, null)
            assertNull(PracticeRepository.scriptProgress(review, result.feedback.copy(source = "AI"), result.metrics, day, null))
            val regular = review.copy(manualReview = false)
            val normal = PracticeRepository.analyze(regular, null)
            assertNull(AttemptMetrics.from(normal.attempt)?.reviewCompleted)
            assertNotNull(PracticeRepository.scriptProgress(regular, normal.feedback, normal.metrics, day, null))
        }
    }
}
