package com.opicih.coach

import com.opicih.coach.ai.AiCoach
import com.opicih.coach.ai.ChatTurn
import com.opicih.coach.ai.CoachContext
import com.opicih.coach.ai.ConvExchange
import com.opicih.coach.ai.EvalInput
import com.opicih.coach.ai.ScriptInput
import com.opicih.coach.ai.ScriptVersions
import com.opicih.coach.analysis.ErrorItem
import com.opicih.coach.analysis.Feedback
import com.opicih.coach.data.db.PracticeMode
import com.opicih.coach.data.repo.PracticeRepository
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The script practice screen saves a local analysis first and runs the AI only when the learner asks. */
class AiOnDemandTest {
    private fun request(transcript: String) = PracticeRepository.Request(
        script = null, topic = "Library", question = "What did you do last weekend?",
        questionType = "PAST_EXPERIENCE", mode = PracticeMode.FREE,
        transcript = transcript, captureMode = "TYPED",
        audioPath = null, durationMs = 0, pauses = null, transcriptFromDeviceStt = false,
    )

    private class FakeAi(private val feedback: Result<Feedback>) : AiCoach {
        var calls = 0
        override val isRealAi = true
        override suspend fun evaluate(input: EvalInput): Result<Feedback> { calls++; return feedback }
        override suspend fun improveScript(input: ScriptInput): Result<ScriptVersions> = error("unused")
        override suspend fun chat(history: List<ChatTurn>, context: CoachContext): Result<String> = error("unused")
        override suspend fun followUp(history: List<ConvExchange>): Result<String> = error("unused")
        override suspend fun summarizeConversation(history: List<ConvExchange>, localFindings: String): Result<String> = error("unused")
    }

    @Test fun localResultOffersAiOnlyForAnswersLongEnough() = runBlocking {
        val long = PracticeRepository.analyze(request("Last weekend I went to the library and I saw a friend there."), ai = null)
        assertEquals("LOCAL", long.feedback.source)
        assertTrue(PracticeRepository.canEvaluateWithAi(long))

        val short = PracticeRepository.analyze(request("I went there."), ai = null)
        assertFalse(PracticeRepository.canEvaluateWithAi(short))
    }

    @Test fun aiResultIsNotOfferedAgain() = runBlocking {
        val ai = FakeAi(Result.success(Feedback(score = 80, source = "AI", engine = "Fake", relevance = 90, specificity = 70, connectedness = 70)))
        val result = PracticeRepository.analyze(request("Last weekend I went to the library and I saw a friend there."), ai)
        assertEquals(1, ai.calls)
        assertEquals("AI", result.feedback.source)
        assertFalse(PracticeRepository.canEvaluateWithAi(result))
    }

    @Test fun localAnalysisNeverCallsTheAi() = runBlocking {
        val ai = FakeAi(Result.failure(IllegalStateException("should not be called")))
        val result = PracticeRepository.analyze(request("Last weekend I went to the library and I saw a friend there."), ai = null)
        assertEquals(0, ai.calls)
        assertNull(result.aiError)
    }

    @Test fun notebookChangeTakesBackOnlyErrorsTheAiDidNotKeep() {
        fun item(key: String) = ErrorItem(key, "GRAMMAR", "ex $key", "fix $key")
        val before = mapOf("a" to item("a"), "b" to item("b"))
        val after = mapOf("b" to item("b"), "c" to item("c"))
        val (removed, added) = PracticeRepository.notebookChange(before, after)
        assertEquals(setOf("a"), removed)
        assertEquals(listOf(item("c")), added)
    }

    @Test fun scriptProgressIsNullWithoutAScript() = runBlocking {
        val local = PracticeRepository.analyze(request("Last weekend I went to the library and I saw a friend there."), ai = null)
        assertNull(PracticeRepository.scriptProgress(request(local.attempt.transcript), local.feedback, local.metrics, 0, null))
    }
}
