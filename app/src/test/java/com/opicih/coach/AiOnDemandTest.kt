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
import com.opicih.coach.analysis.PauseMetrics
import com.opicih.coach.data.prefs.CaptureMode
import com.opicih.coach.data.prefs.Settings
import com.opicih.coach.learning.CAPTURE_CLOUD_STT
import com.opicih.coach.learning.CapturePolicy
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

    @Test fun failedEvaluationRetriesWithTheSavedTranscriptWithoutAnotherAudioUpload() = runBlocking {
        val recording = request("").copy(captureMode = "RECORD_ONLY", audioPath = "answer.wav",
            captureNote = CapturePolicy.ON_REQUEST_NOTE)
        val local = PracticeRepository.analyze(recording, ai = null)
        assertEquals(recording, PracticeRepository.evaluationRequest(recording, local))

        val text = "Last weekend I went to the library and I saw a friend there."
        val transcribed = recording.copy(transcript = text, captureMode = CAPTURE_CLOUD_STT, captureNote = null)
        val failed = PracticeRepository.analyze(transcribed, FakeAi(Result.failure(IllegalStateException("timeout"))))
        assertEquals("timeout", failed.aiError)
        assertFalse(PracticeRepository.needsTranscript(failed))
        val retry = PracticeRepository.evaluationRequest(recording, failed)
        assertEquals(transcribed, retry)
        val success = PracticeRepository.analyze(retry, FakeAi(Result.success(Feedback(score = 80, source = "AI"))))
        assertEquals("AI", success.feedback.source)
        assertEquals(text, success.attempt.transcript)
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

    // ---- No Gemini call when the recording stops (CapturePolicy.forSpeakingPractice)
    private val ready = Settings(cloudSttEnabled = true, audioUploadConsent = true, captureMode = CaptureMode.RECORD_ONLY)

    @Test fun scriptRecallUsesTheDeviceRecognizerEvenWhenRecordingIsChosen() {
        for (mode in CapturePolicy.RECALL_MODES) {
            val choice = CapturePolicy.forSpeakingPractice(mode, ready, hasGeminiKey = true)
            assertEquals(mode.name, CaptureMode.LIVE_STT, choice.mode)
            assertFalse(choice.transcribeOnRequest)
        }
    }

    @Test fun freeAnswersKeepTheRecordingForTranscriptionOnRequest() {
        for (mode in CapturePolicy.ON_REQUEST_MODES) {
            val choice = CapturePolicy.forSpeakingPractice(mode, ready, hasGeminiKey = true)
            assertEquals(mode.name, CaptureMode.RECORD_ONLY, choice.mode)
            assertTrue(choice.transcribeOnRequest)
            assertTrue(choice.verbatim)
        }
        // Without consent the recording could never be transcribed, so the learner's own capture choice is kept.
        val noConsent = CapturePolicy.forSpeakingPractice(PracticeMode.FREE, ready.copy(audioUploadConsent = false), true)
        assertFalse(noConsent.transcribeOnRequest)
        assertFalse(CapturePolicy.forSpeakingPractice(PracticeMode.VARIATION, ready, hasGeminiKey = false).transcribeOnRequest)
    }

    @Test fun everySpeakingScreenModeHasAPolicy() {
        val speakingModes = PracticeMode.entries - setOf(PracticeMode.MOCK, PracticeMode.SAIL_CONVERSATION, PracticeMode.HOTEL_ROLEPLAY, PracticeMode.DIAGNOSTIC)
        assertEquals(speakingModes.toSet(), CapturePolicy.RECALL_MODES + CapturePolicy.ON_REQUEST_MODES)
    }

    @Test fun aRecordingWithoutTextCanBeSentToTheAi() = runBlocking {
        val recording = request("").copy(
            captureMode = "RECORD_ONLY", audioPath = "answer.wav", durationMs = 30_000,
            pauses = PauseMetrics(30_000, 24_000, 1, 2_500, 600), captureNote = CapturePolicy.ON_REQUEST_NOTE,
        )
        val saved = PracticeRepository.analyze(recording, ai = null)
        assertEquals(0, saved.metrics.discourse.wordCount)
        assertTrue(PracticeRepository.needsTranscript(saved))
        assertTrue(PracticeRepository.canEvaluateWithAi(saved))
        assertTrue(saved.feedback.limits.contains(CapturePolicy.ON_REQUEST_NOTE))
    }

    @Test fun theResultSaysWhyThereIsNoAiButton() = runBlocking {
        val oneWord = PracticeRepository.analyze(request("Hello."), ai = null)
        assertTrue(PracticeRepository.aiUnavailableReason(oneWord, aiOn = true, hasKey = true, canTranscribe = true)!!.contains("1개뿐"))
        val long = PracticeRepository.analyze(request("Last weekend I went to the library and I saw a friend there."), ai = null)
        assertNull(PracticeRepository.aiUnavailableReason(long, aiOn = true, hasKey = true, canTranscribe = false))
        assertTrue(PracticeRepository.aiUnavailableReason(long, aiOn = false, hasKey = true, canTranscribe = true)!!.contains("AI 사용"))
        assertTrue(PracticeRepository.aiUnavailableReason(long, aiOn = true, hasKey = false, canTranscribe = false)!!.contains("API 키"))
        val recording = PracticeRepository.analyze(request("").copy(audioPath = "a.wav", pauses = PauseMetrics(10_000, 8_000, 0, 0, 300)), ai = null)
        assertTrue(PracticeRepository.aiUnavailableReason(recording, aiOn = true, hasKey = true, canTranscribe = false)!!.contains("전사"))
        assertNull(PracticeRepository.aiUnavailableReason(recording, aiOn = true, hasKey = true, canTranscribe = true))
    }
}
