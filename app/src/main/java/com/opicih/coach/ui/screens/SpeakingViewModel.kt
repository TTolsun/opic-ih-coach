package com.opicih.coach.ui.screens

import com.opicih.coach.learning.FrameChip
import com.opicih.coach.learning.QuestionItem
import com.opicih.coach.learning.DiagnosticPractice
import com.opicih.coach.learning.DiagnosticFocus
import com.opicih.coach.learning.scriptQuestion
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.opicih.coach.AppContainer
import com.opicih.coach.analysis.TextNormalizer
import com.opicih.coach.data.db.ContentSource
import com.opicih.coach.data.db.PracticeMode
import com.opicih.coach.data.db.QuestionEntity
import com.opicih.coach.data.db.QuestionType
import com.opicih.coach.data.db.ScriptEntity
import com.opicih.coach.data.prefs.CaptureMode
import com.opicih.coach.data.repo.AnalyzedAttempt
import com.opicih.coach.data.repo.ExamRepository
import com.opicih.coach.data.repo.PracticeRepository
import com.opicih.coach.analysis.VerbatimMarkup
import com.opicih.coach.data.prefs.Settings
import com.opicih.coach.learning.CaptureChoice
import com.opicih.coach.learning.CapturePolicy
import com.opicih.coach.learning.FrameMatcher
import com.opicih.coach.learning.LadderLevel
import com.opicih.coach.learning.LadderResult
import com.opicih.coach.learning.ParagraphLadder
import com.opicih.coach.learning.transferCandidates
import com.opicih.coach.speech.SpeakingCapture
import com.opicih.coach.speech.CaptureResult
import com.opicih.coach.learning.SpeakingDiagnostic
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.time.LocalDate

/** How an answer did against the mode's own goal (frame use, ladder level). Shown under the result card. */
data class PracticeCheck(
    val frameUsage: List<Pair<FrameChip, Boolean>> = emptyList(),
    val ladder: LadderResult? = null,
)

enum class Phase { IDLE, RECORDING, PROCESSING, RESULT }

data class SpeakingUi(
    val mode: PracticeMode = PracticeMode.BLIND,
    val question: QuestionItem? = null,
    val scripts: List<ScriptEntity> = emptyList(),
    val phase: Phase = Phase.IDLE,
    val elapsedMs: Long = 0,
    val level: Float = 0f,
    val liveText: String = "",
    val result: AnalyzedAttempt? = null,
    val error: String? = null,
    val showTypedFallback: Boolean = false,
    val shadowIndex: Int = 0,
    val captureMode: CaptureMode = CaptureMode.LIVE_STT,
    val replays: Int = 0,
    /** PARAGRAPH_LADDER: the level the learner is trying now. Null in every other mode. */
    val ladder: LadderLevel? = null,
    val check: PracticeCheck? = null,
    val reviewDueEpochDay: Long? = null,
    val transferUnavailable: Boolean = false,
    /** The shown result was analysed locally and can be sent to the AI on request. */
    val aiAvailable: Boolean = false,
    val aiRunning: Boolean = false,
    val savingReview: Boolean = false,
    val reviewFinished: Boolean = false,
    /** Why the AI button is not shown for this result; null when it is (or the result is from the AI). */
    val aiHint: String? = null,
)

class SpeakingViewModel(
    private val c: AppContainer,
    private val capture: SpeakingCapture,
    private val correctionExpressions: List<String> = emptyList(),
    private val manualReview: Boolean = false,
) : ViewModel() {
    private val _ui = MutableStateFlow(SpeakingUi())
    val ui: StateFlow<SpeakingUi> = _ui
    private var bank: List<QuestionEntity> = emptyList()
    private var tick: Job? = null
    private var questionLoad: Job? = null
    private var configured = false
    private var loadingInitialScript = false
    private var openingReview = false
    private var reviewRoute = false
    private var recallRoute = false
    private var sceneTurn: SceneStep? = null
    private var untranscribed: CaptureResult? = null

    internal fun openSceneTurn(turn: SceneStep, question: QuestionItem) {
        if (sceneTurn == turn && _ui.value.question == question) return
        stopAudio()
        sceneTurn = turn
        _ui.update { it.copy(mode = PracticeMode.FREE, liveText = "") }
        showQuestion(question)
    }

    fun playPendingRecording() {
        untranscribed?.audioPath?.let { path -> c.player.play(File(path), 1f) { msg -> _ui.update { it.copy(error = msg) } } }
    }

    val hasPendingRecording get() = untranscribed?.audioPath != null

    // Declared before init: the settings collector below may set it while init runs.
    private var latestSettings = Settings()

    init {
        viewModelScope.launch {
            bank = c.dao.questions()
            c.dao.scriptsFlow().collect { list ->
                _ui.update { u ->
                    // Keep the current script object fresh (mastery, approved versions).
                    val q = u.question?.let { q -> q.script?.let { s -> list.firstOrNull { it.id == s.id }?.let { q.copy(script = it) } } ?: q }
                    u.copy(scripts = list, question = q)
                }
                if (_ui.value.question == null && configured && !loadingInitialScript && !recallRoute && !reviewRoute) next()
            }
        }
        viewModelScope.launch {
            c.settings.flow.collect { s ->
                latestSettings = s
                // Turning the AI on or off in settings shows or hides the button for the result on screen.
                _ui.update { withAiState(it.copy(captureMode = s.captureMode)) }
            }
        }
    }

    /** How the answer being recorded is captured (see [CapturePolicy]); null before the first recording. */
    private var activeChoice: CaptureChoice? = null

    /** Called once from navigation arguments. */
    fun configure(scriptId: Long?, mode: PracticeMode?, reviewId: Long?, recall: Boolean, prompt: String?, diagnostic: DiagnosticPractice? = null) {
        if (configured) return
        loadingInitialScript = scriptId != null && scriptId > 0
        configured = true
        recallRoute = recall
        if (recall) {
            _ui.update { it.copy(mode = PracticeMode.FREE) }
            nextRecall(scriptId, prompt)
            return
        }
        reviewRoute = reviewId != null || diagnostic != null
        openingReview = reviewRoute
        viewModelScope.launch {
            if (diagnostic != null) {
                val answer = c.dao.diagnosticAttempt(diagnostic.answerId)
                val focus = answer?.let(DiagnosticFocus::observations)?.find { it.criterion == diagnostic.criterion }
                openingReview = false
                _ui.update { it.copy(mode = PracticeMode.FREE) }
                if (answer == null || focus == null) {
                    _ui.update { it.copy(error = "연습할 진단 답변을 찾을 수 없습니다.") }
                } else {
                    showQuestion(QuestionItem(answer.topic, answer.questionText, answer.questionType, "진단 후 연습",
                        mission = focus.instruction(c.settings.current().profile), missionQuestion = answer.questionText,
                        diagnosticPractice = diagnostic))
                }
                return@launch
            }
            if (reviewId != null) {
                val review = c.dao.dueSpeakingReview(reviewId, ExamRepository.nowKst().toLocalDate().toEpochDay())
                openingReview = false
                if (review == null) {
                    _ui.update { it.copy(mode = PracticeMode.FREE, error = "다시 말할 질문이 없습니다.") }
                } else {
                    _ui.update { it.copy(mode = PracticeMode.FREE) }
                    val source = bank.firstOrNull { it.text == review.questionText }?.sourceLabel ?: "다시 말하기"
                    showQuestion(QuestionItem(review.topic, review.questionText, review.questionType, source, reviewId = review.id))
                }
                return@launch
            }
            val s = scriptId?.takeIf { it > 0 }?.let { c.dao.script(it) }
            val m = mode ?: if (s != null) PracticeMode.KEYWORD else PracticeMode.BLIND
            _ui.update { it.copy(mode = m) }
            if (s != null) setScript(s)
            else if (loadingInitialScript) {
                _ui.update { it.copy(error = "이 대본을 찾을 수 없습니다.") }
            } else next()
            if (s != null) loadingInitialScript = false
        }
    }

    fun setMode(m: PracticeMode) {
        if (openingReview || _ui.value.phase in setOf(Phase.RECORDING, Phase.PROCESSING)) return
        _ui.update { it.copy(mode = m, result = null, phase = Phase.IDLE, shadowIndex = 0, error = null, ladder = null, check = null) }
        val s = _ui.value.question?.script
        if (m.usesScript && s != null) setScript(s) else next()
    }

    fun setScript(s: ScriptEntity) {
        questionLoad?.cancel()
        showQuestion(scriptQuestion(s, _ui.value.mode, bank))
    }

    /** A suggested answer is revealed on request. A different relevant story is equally valid. */
    private fun nextRecall(scriptId: Long? = null, prompt: String? = null) {
        questionLoad?.cancel()
        questionLoad = viewModelScope.launch {
            val scripts = c.dao.scripts().filter { it.question.isNotBlank() && (it.source != ContentSource.AI_SAMPLE.name || it.id == scriptId) }
            val previous = _ui.value.question
            val source = if (scriptId != null && scriptId > 0) scripts.find { it.id == scriptId }
                else scripts.filter { it.id != previous?.recallScript?.id }.ifEmpty { scripts }.randomOrNull()
            if (source == null) {
                showQuestion(null)
                _ui.update { it.copy(error = "연습할 대본이 없습니다.") }
                return@launch
            }
            val text = prompt?.takeIf { it.isNotBlank() } ?: run {
                val pool = (c.seed.reuseQuestions(source) + source.question).distinct()
                pool.filter { it != previous?.text }.ifEmpty { pool }.random()
            }
            stopAudio()
            showQuestion(QuestionItem(source.topic, text, source.questionType, "내 대본 연습", recallScript = source))
        }
    }

    /** Next question: due scripts first for script modes, Survey/focus topics first for free speaking. */
    fun next() {
        if (openingReview || _ui.value.phase in setOf(Phase.RECORDING, Phase.PROCESSING)) return
        if (recallRoute) {
            nextRecall()
            return
        }
        questionLoad?.cancel()
        questionLoad = viewModelScope.launch {
            val st = c.settings.current()
            val mode = _ui.value.mode
            val current = _ui.value.question
            val q = if (mode.usesScript) {
                val scripts = _ui.value.scripts.ifEmpty { c.dao.scripts() }
                val today = LocalDate.now().toEpochDay()
                val pick = scripts.filter { it.id != current?.script?.id }
                    .sortedWith(compareBy<ScriptEntity> { it.dueEpochDay > today }.thenBy { it.masteryScore }.thenBy { it.dueEpochDay })
                    .let { list -> list.take(4).shuffled().firstOrNull() ?: scripts.firstOrNull() }
                pick?.let { scriptQuestion(it, mode, bank) }
            } else {
                if (bank.isEmpty()) bank = c.dao.questions()
                val preferred = st.focusTopics + st.surveyTopics
                val all = bank.filter { b -> preferred.any { p -> b.topic.contains(p.substringBefore(" "), true) } }.ifEmpty { bank }
                // The ladder needs a question that invites a past story; fall back to any question if none matches.
                val pool = if (mode == PracticeMode.PARAGRAPH_LADDER) all.filter { it.type == QuestionType.PAST_EXPERIENCE.name }.ifEmpty { all } else all
                pool.filter { it.text != current?.text }.randomOrNull()?.let {
                    when (mode) {
                        PracticeMode.FRAME_ATTACH -> frameQuestion(it, it.sourceLabel)
                        PracticeMode.PARAGRAPH_LADDER -> QuestionItem(it.topic, it.text, it.type, it.sourceLabel, mission = LadderLevel.ONE.missionKo)
                        else -> QuestionItem(it.topic, it.text, it.type, it.sourceLabel)
                    }
                }
            }
            val ladder = if (mode == PracticeMode.PARAGRAPH_LADDER && q != null) LadderLevel.ONE else null
            showQuestion(q, ladder)
        }
    }

    fun nextSameType() {
        val attempt = _ui.value.result?.attempt?.takeIf { it.mode == PracticeMode.FREE.name } ?: return
        questionLoad?.cancel()
        questionLoad = viewModelScope.launch {
            val candidate = transferCandidates(bank, attempt, c.dao.answeredQuestionTexts()).randomOrNull()
            if (_ui.value.result?.attempt?.id != attempt.id) return@launch
            if (candidate == null) {
                _ui.update { it.copy(transferUnavailable = true) }
            } else {
                stopAudio()
                showQuestion(QuestionItem(candidate.topic, candidate.text, candidate.type, candidate.sourceLabel))
            }
        }
    }

    fun scheduleReview() {
        val attempt = _ui.value.result?.attempt?.takeIf { it.mode == PracticeMode.FREE.name } ?: return
        viewModelScope.launch {
            val due = ExamRepository.nowKst().toLocalDate().plusDays(3).toEpochDay()
            c.dao.scheduleSpeakingReview(attempt.id, due)
            val scheduled = c.dao.speakingReviewDate(attempt.questionText)
            _ui.update { if (it.result?.attempt?.id == attempt.id) it.copy(reviewDueEpochDay = scheduled) else it }
        }
    }

    private fun showQuestion(question: QuestionItem?, ladder: LadderLevel? = null) {
        _ui.update {
            it.copy(
                question = question, result = null, phase = Phase.IDLE, shadowIndex = 0, error = null,
                replays = 0, showTypedFallback = false, ladder = ladder, check = null,
                reviewDueEpochDay = null, transferUnavailable = false,
            )
        }
    }

    private val QuestionEntity.sourceLabel: String
        get() = if (source == "USER_LIST") "내 기출 정리 자료(비공식)" else "AI 생성 연습 문제"

    /** A new question plus one or two approved frames to use in the answer (none when the learner has approved none). */
    private suspend fun frameQuestion(b: QuestionEntity, label: String): QuestionItem {
        val chips = pickFrames()
        return QuestionItem(b.topic, b.text, b.type, label, mission = frameMission(chips), frames = chips)
    }

    private suspend fun pickFrames(): List<FrameChip> =
        c.frames.approved().shuffled().take(FRAMES_PER_QUESTION).map { FrameChip(it.pattern, it.hintKo) }

    private fun frameMission(chips: List<FrameChip>): String? =
        chips.takeIf { it.isNotEmpty() }?.joinToString(" / ") { it.pattern }?.let { "문장 틀을 써서 답하세요: $it" }

    /**
     * The frames screen can approve frames while this question is open. When the current question was built with none,
     * pick them now instead of making the learner skip the question to see them.
     */
    fun refreshFrames() {
        val u = _ui.value
        val q = u.question ?: return
        if (u.mode != PracticeMode.FRAME_ATTACH || q.frames.isNotEmpty() || u.phase == Phase.RECORDING || u.phase == Phase.PROCESSING) return
        viewModelScope.launch {
            val chips = pickFrames()
            if (chips.isEmpty()) return@launch
            _ui.update { cur ->
                val now = cur.question
                if (now == null || now.text != q.text || now.frames.isNotEmpty()) cur
                else cur.copy(question = now.copy(frames = chips, mission = frameMission(chips)))
            }
        }
    }

    /** Ladder: keep the same question and try the next level after passing one. */
    fun ladderAdvance() {
        val u = _ui.value
        val next = u.ladder?.next() ?: return
        if (u.phase == Phase.RECORDING) return
        _ui.update { it.copy(ladder = next, question = it.question?.copy(mission = next.missionKo), result = null, check = null, phase = Phase.IDLE, error = null, replays = 0, showTypedFallback = false) }
    }

    fun playQuestion(rate: Float = 1.0f) {
        val q = _ui.value.question ?: return
        viewModelScope.launch {
            val r = rate * c.settings.current().ttsRate.coerceIn(0.5f, 1.5f) / 0.9f
            c.tts.speak(q.text, r)
            _ui.update { it.copy(replays = it.replays + 1) }
        }
    }

    fun speakText(text: String, rate: Float = 1.0f) = c.tts.speak(text, rate)

    fun stopAudio() { c.tts.stop(); c.player.stop() }

    fun shadowSentences(): List<String> = _ui.value.question?.script?.studyText?.let { TextNormalizer.sentences(it) }.orEmpty()

    fun shadowMove(delta: Int) {
        val n = shadowSentences().size
        _ui.update { it.copy(shadowIndex = (it.shadowIndex + delta).coerceIn(0, (n - 1).coerceAtLeast(0)), result = null, phase = Phase.IDLE) }
    }

    fun toggleMic() {
        when (_ui.value.phase) {
            Phase.RECORDING -> stop()
            Phase.PROCESSING -> Unit
            else -> start()
        }
    }

    private fun start() {
        questionLoad?.cancel()
        c.tts.stop(); c.player.stop()
        // No Gemini call when the recording stops: script recall uses the device recognizer, and free answers keep the
        // recording for a verbatim transcription the learner asks for (CapturePolicy.forSpeakingPractice).
        // A scene turn needs the text to go on, so it keeps the automatic transcription.
        val choice = if (sceneTurn != null) CapturePolicy.choose(_ui.value.mode, latestSettings, c.hasGeminiKey())
            else CapturePolicy.forSpeakingPractice(_ui.value.mode, latestSettings, c.hasGeminiKey())
        activeChoice = choice
        val err = capture.start(viewModelScope, choice.mode)
        if (err != null) { _ui.update { it.copy(error = err, showTypedFallback = true) }; return }
        discardPendingRecording()
        _ui.update { it.copy(phase = Phase.RECORDING, error = null, liveText = "", elapsedMs = 0, result = null, showTypedFallback = false) }
        tick?.cancel()
        tick = viewModelScope.launch {
            while (isActive && _ui.value.phase == Phase.RECORDING) {
                val live = capture.liveState.value
                val lvl = if (choice.mode == CaptureMode.LIVE_STT) ((live.level + 2f) / 12f) else (capture.recorderLevel.value / 6000f)
                _ui.update { it.copy(elapsedMs = capture.elapsedMs, level = lvl.coerceIn(0f, 1f), liveText = live.fullText) }
                if (live.error != null && !live.active && choice.mode == CaptureMode.LIVE_STT) { stop(); break }
                if (capture.elapsedMs > MAX_ANSWER_MS) { stop(); break }
                delay(100)
            }
        }
    }

    fun stop(completeReview: Boolean = true) {
        if (_ui.value.phase != Phase.RECORDING) return
        tick?.cancel()
        _ui.update { it.copy(phase = Phase.PROCESSING) }
        viewModelScope.launch {
            val st = c.settings.current()
            val onRequest = activeChoice?.transcribeOnRequest == true
            val r = capture.stop(if (onRequest) null else c.transcriber(st))
            val interruptedStory = !completeReview && _ui.value.question?.storyPractice == true
            if (sceneTurn != null && (interruptedStory || !SpeakingDiagnostic.hasUsableTranscript(r.transcript))) {
                untranscribed = r
                _ui.update { it.copy(phase = Phase.IDLE, showTypedFallback = true,
                    error = "영어 답변을 확인할 수 없어요. 말한 내용을 입력하거나 다시 녹음해 주세요.") }
                return@launch
            }
            // A verbatim transcription that failed (network, quota) leaves a recording but no text. Offer the typed
            // fallback instead of saving a score-less answer, as for a failed live recognizer.
            // A recording kept for transcription on request is saved without text on purpose.
            if (r.transcript.isBlank() && (r.audioPath == null || activeChoice?.verbatim == true) && !(onRequest && r.audioPath != null)) {
                _ui.update { it.copy(phase = Phase.IDLE, error = r.warning ?: "인식된 영어 문장이 없습니다. 다시 말하거나, 말한 내용을 직접 입력하세요.", showTypedFallback = true) }
                return@launch
            }
            analyze(r.transcript, r.captureMode, r.audioPath, r.durationMs, r.pauses, r.fromDeviceStt, r.warning, activeChoice?.note, completeReview)
        }
    }

    /** Recovery path when STT fails: the user types what they said. */
    fun submitTyped(text: String) {
        if (text.isBlank() || _ui.value.phase in setOf(Phase.RECORDING, Phase.PROCESSING)) return
        questionLoad?.cancel()
        _ui.update { it.copy(phase = Phase.PROCESSING, showTypedFallback = false, error = null) }
        val recording = untranscribed
        viewModelScope.launch {
            analyze(text.trim(), "TYPED", recording?.audioPath, recording?.durationMs ?: 0, recording?.pauses, false, null, null)
        }
    }

    private suspend fun analyze(transcript: String, captureMode: String, audio: String?, duration: Long, pauses: com.opicih.coach.analysis.PauseMetrics?, fromStt: Boolean, warning: String?, captureNote: String?, completeReview: Boolean = true) {
        val st = c.settings.current()
        val u = _ui.value
        val q = u.question ?: return
        val target = if (u.mode == PracticeMode.SHADOWING) shadowSentences().getOrNull(u.shadowIndex) else null
        val req = PracticeRepository.Request(
            script = q.script, topic = q.topic, question = q.text, questionType = q.type, mode = u.mode,
            transcript = transcript, captureMode = captureMode, audioPath = audio, durationMs = duration,
            pauses = pauses, transcriptFromDeviceStt = fromStt, requiredTense = q.requiredTense, mission = q.mission, target = target, captureNote = captureNote,
            speakingReviewId = q.reviewId.takeIf { completeReview },
            missionQuestion = q.missionQuestion,
            // An interrupted retry is still guided, but cannot complete the daily task.
            guidedRetry = sceneTurn == SceneStep.RETRY || q.diagnosticPractice != null || q.storyPractice,
            diagnosticPractice = q.diagnosticPractice.takeIf { completeReview },
            correctionExpressions = correctionExpressions,
            manualReview = manualReview,
        )
        val examEpochDay = c.exams.focusEpochDay()
        // Only local analysis runs here. The AI evaluation is the learner's choice on the result screen (runAi).
        val res = runCatching { c.practice.analyzeAndSave(req, ai = null, examEpochDay = examEpochDay) }
        res.onSuccess { a ->
            // The saved attempt now owns the recording, including while the review date is being loaded.
            untranscribed = null
            // An AI evaluation still running for the previous answer would block the button for this one. Cancelling
            // it is safe: its database write is one transaction, so it either finished or did not happen.
            aiJob?.cancel()
            savedRequest = SavedRequest(a.attempt.id, req, examEpochDay)
            val check = checkFor(u, q, transcript, a)
            val reviewDate = if (u.mode == PracticeMode.FREE) c.dao.speakingReviewDate(q.text) else null
            _ui.update {
                it.copy(
                    phase = Phase.RESULT, result = a, check = check, reviewDueEpochDay = reviewDate, transferUnavailable = false,
                    aiRunning = false, error = warning,
                ).let(::withAiState)
            }
        }.onFailure { e ->
            _ui.update { it.copy(phase = Phase.IDLE, error = "분석 중 오류: ${e.message}") }
        }
    }

    /** The mode's own goal: which frames were used, and whether the ladder level was reached. Null for other modes. */
    private fun checkFor(u: SpeakingUi, q: QuestionItem, rawTranscript: String, a: AnalyzedAttempt): PracticeCheck? {
        // A verbatim transcript carries [self-correction]/[abandoned] marks that are not part of what was said.
        val transcript = VerbatimMarkup.parse(rawTranscript).clean
        return when {
            u.mode == PracticeMode.FRAME_ATTACH && q.frames.isNotEmpty() ->
                PracticeCheck(frameUsage = q.frames.map { it to FrameMatcher.used(it.pattern, transcript) })
            u.mode == PracticeMode.PARAGRAPH_LADDER && u.ladder != null ->
                PracticeCheck(ladder = ParagraphLadder.judge(u.ladder, a.metrics.discourse, SENTENCE_PUNCTUATION.containsMatchIn(transcript)))
            else -> null
        }
    }

    /**
     * Whether the result card offers the AI: it is turned on, the answer can go further (see
     * [PracticeRepository.canEvaluateWithAi]), and a recording without text can be transcribed.
     */
    private fun aiAvailableFor(a: AnalyzedAttempt, s: Settings): Boolean =
        a.feedback.source != "AI" && aiHintFor(a, s) == null

    private fun aiHintFor(a: AnalyzedAttempt, s: Settings): String? = PracticeRepository.aiUnavailableReason(
        a, aiOn = s.aiEnabled && s.aiTextConsent, hasKey = c.hasGeminiKey(), canTranscribe = c.transcriber(s) != null,
    )

    /**
     * Sets the button and its hint together for the shown result, from the newest settings and key, so an answer
     * published after a settings change never shows an outdated state.
     */
    private fun withAiState(u: SpeakingUi): SpeakingUi {
        val r = u.result ?: return u.copy(aiAvailable = false, aiHint = null)
        return u.copy(aiAvailable = aiAvailableFor(r, latestSettings), aiHint = aiHintFor(r, latestSettings))
    }

    /** A Gemini key saved in Settings is not part of the settings flow, so the screen asks again when it resumes. */
    fun refreshAiState() = _ui.update(::withAiState)

    /** The request the shown result was saved with, so the AI evaluation is asked for exactly that answer. */
    private class SavedRequest(val attemptId: Long, val req: PracticeRepository.Request, val examEpochDay: Long?)
    private var savedRequest: SavedRequest? = null
    private var aiJob: Job? = null

    fun completeScriptReview() {
        val u = _ui.value
        val shown = u.result ?: return
        val saved = savedRequest?.takeIf { it.attemptId == shown.attempt.id } ?: return
        if (!manualReview || u.phase != Phase.RESULT || u.aiRunning || u.savingReview || u.reviewFinished) return
        _ui.update { it.copy(savingReview = true, error = null) }
        viewModelScope.launch {
            try {
                c.practice.completeScriptReview(saved.req, shown, saved.examEpochDay)
                _ui.update { it.copy(savingReview = false, reviewFinished = true) }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                _ui.update { it.copy(savingReview = false, error = "복습 완료를 저장하지 못했어요. 다시 시도해 주세요.") }
            }
        }
    }

    /** Runs the AI evaluation on the shown, already saved answer and replaces its local result. */
    fun runAi() {
        val u = _ui.value
        val shown = u.result ?: return
        val saved = savedRequest?.takeIf { it.attemptId == shown.attempt.id } ?: return
        if (u.phase != Phase.RESULT || u.aiRunning || u.savingReview || u.reviewFinished || aiJob?.isActive == true) return
        _ui.update { it.copy(aiRunning = true, error = null) }
        aiJob = viewModelScope.launch {
            val ai = c.realAi(c.settings.current())
            if (ai == null) {
                _ui.update { withAiState(it.copy(aiRunning = false, error = "설정에서 AI 사용을 켜고 Gemini 키를 저장해야 AI 분석을 할 수 있습니다.")) }
                return@launch
            }
            val st = c.settings.current()
            val outcome = runCatching {
                c.practice.evaluateSavedWithAi(saved.req, shown, ai, c.transcriber(st), saved.examEpochDay).getOrThrow()
            }
            _ui.update { now ->
                // The learner may have moved on (retry, next question) while the AI was working.
                if (now.result?.attempt?.id != shown.attempt.id) return@update now.copy(aiRunning = false)
                outcome.fold(
                    onSuccess = { updated ->
                        if (updated == null) now.copy(aiRunning = false, aiAvailable = false, aiHint = null, error = "이 기록이 바뀌어 AI 분석 결과를 저장하지 않았습니다.")
                        else withAiState(now.copy(
                            result = updated, aiRunning = false,
                            // Frame use and ladder level are judged from the text, which a transcription just filled in.
                            check = now.question?.let { q -> checkFor(now, q, updated.attempt.transcript, updated) } ?: now.check,
                            error = updated.aiError?.let { e -> "AI 평가 실패: $e (받아쓴 내용과 로컬 분석은 저장했습니다)" },
                        ))
                    },
                    // The AI error text already says the local result is kept.
                    onFailure = { e -> now.copy(aiRunning = false, error = "AI 분석 실패: ${e.message}") },
                )
            }
        }
    }

    fun playRecording(speed: Float) {
        val path = _ui.value.result?.attempt?.audioPath ?: return
        c.player.play(File(path), speed) { msg -> _ui.update { it.copy(error = msg) } }
    }

    fun retry() = _ui.update { it.copy(phase = Phase.IDLE, result = null, error = null) }

    fun dismissError() = _ui.update { it.copy(error = null) }

    /** App went to background or the screen left: never keep the mic open. */
    fun onBackground() { if (_ui.value.phase == Phase.RECORDING) stop(completeReview = false) }

    override fun onCleared() {
        discardPendingRecording()
        capture.release()
        c.tts.stop(); c.player.stop()
    }

    private fun discardPendingRecording() {
        untranscribed?.audioPath?.let { File(it).delete() }
        untranscribed = null
    }

    companion object {
        const val MAX_ANSWER_MS = 180_000L
        const val FRAMES_PER_QUESTION = 2
        private val SENTENCE_PUNCTUATION = Regex("[.!?]")
    }
}
