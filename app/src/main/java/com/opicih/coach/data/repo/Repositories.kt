package com.opicih.coach.data.repo

import com.opicih.coach.analysis.TransferCheck
import com.opicih.coach.ai.AiCoach
import com.opicih.coach.ai.Transcriber
import com.opicih.coach.ai.EvalInput
import com.opicih.coach.ai.ScriptInput
import com.opicih.coach.analysis.AnalysisInput
import com.opicih.coach.analysis.CompareResult
import com.opicih.coach.analysis.DiscourseAnalyzer
import com.opicih.coach.analysis.DiscourseMetrics
import com.opicih.coach.analysis.ErrorCounts
import com.opicih.coach.analysis.VerbatimMarkup
import com.opicih.coach.analysis.Feedback
import com.opicih.coach.analysis.FeedbackComposer
import com.opicih.coach.analysis.PauseMetrics
import com.opicih.coach.analysis.ScriptComparator
import com.opicih.coach.analysis.TextNormalizer
import com.opicih.coach.analysis.taskCorrection
import com.opicih.coach.analysis.withCanonicalKey
import androidx.room.withTransaction
import com.opicih.coach.data.db.AppDatabase
import com.opicih.coach.data.db.MorningReviewEntity
import com.opicih.coach.data.db.ContentSource
import com.opicih.coach.data.db.DailyLogEntity
import com.opicih.coach.data.db.ErrorPatternEntity
import com.opicih.coach.data.db.ImportSourceEntity
import com.opicih.coach.data.db.MasteryState
import com.opicih.coach.data.db.PracticeAttemptEntity
import com.opicih.coach.data.db.PracticeMode
import com.opicih.coach.data.db.QuestionType
import com.opicih.coach.data.db.RevisionOrigin
import com.opicih.coach.data.db.RevisionStatus
import com.opicih.coach.data.db.ScriptEntity
import com.opicih.coach.data.db.ScriptRevisionEntity
import com.opicih.coach.data.db.StoryEntity
import com.opicih.coach.learning.StoryMap
import com.opicih.coach.data.db.ScriptVersion
import com.opicih.coach.importer.DuplicateLinker
import com.opicih.coach.importer.ParsedScript
import com.opicih.coach.learning.CAPTURE_CLOUD_STT
import com.opicih.coach.learning.CoachingRecord
import com.opicih.coach.learning.DiagnosticReport
import com.opicih.coach.learning.GlossaryGrowth
import com.opicih.coach.learning.HotelRoleplay
import com.opicih.coach.learning.HotelStage
import com.opicih.coach.learning.MasteryRules
import com.opicih.coach.learning.CorrectionExpressions
import com.opicih.coach.learning.ScoreKind
import com.opicih.coach.learning.SpeakingDiagnostic
import com.opicih.coach.learning.DiagnosticPractice
import com.opicih.coach.learning.SrsScheduler
import com.opicih.coach.learning.MorningReviewRules
import com.opicih.coach.learning.MorningRoutineBuilder
import com.opicih.coach.learning.MorningItem
import com.opicih.coach.learning.Glossary
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.time.LocalDate

@Serializable
data class AttemptMetrics(
    val discourse: DiscourseMetrics,
    val pauses: PauseMetrics? = null,
    val compare: CompareResult? = null,
    /** Tense errors, abandoned sentences and self-corrections (#25). Null in rows saved before this field existed. */
    val errorCounts: ErrorCounts? = null,
    /** Local transcript score retained even when AI feedback is shown. */
    val localScore: Int? = null,
    /** This record uses the flow score. False for memorization scores and older rubric scores. */
    val speakingFlow: Boolean = false,
    val hotelStage: HotelStage? = null,
    /** 새 질문 적용 체크 for 바뀐 질문 / 응용 미션. Null for other modes and older rows. */
    val transfer: TransferCheck? = null,
    val coaching: CoachingRecord? = null,
    val diagnostic: DiagnosticReport? = null,
    val guidedRetry: Boolean = false,
    val usedCorrection: String? = null,
    val diagnosticPractice: DiagnosticPractice? = null,
    /** Null for ordinary practice and older records. A manual review starts pending. */
    val reviewCompleted: Boolean? = null,
) {
    val usableForIndependentAssessment: Boolean
        get() = diagnosticPractice == null && !guidedRetry && coaching?.usableForIndependentAssessment != false

    companion object {
        fun from(attempt: PracticeAttemptEntity): AttemptMetrics? =
            runCatching { appJson.decodeFromString(serializer(), attempt.metricsJson) }.getOrNull()
    }
}

fun PracticeAttemptEntity.measuredScore(metrics: AttemptMetrics? = AttemptMetrics.from(this)): Int? =
    when {
        mode == PracticeMode.DIAGNOSTIC.name -> null
        metrics?.usableForIndependentAssessment == false -> null
        metrics?.speakingFlow == true -> metrics.localScore
        else -> score.takeIf { wordCount > 0 }
    }

data class AnalyzedAttempt(
    val attempt: PracticeAttemptEntity,
    val feedback: Feedback,
    val metrics: AttemptMetrics,
    val previous: PracticeAttemptEntity?,
    val aiError: String? = null,
    /** What saving this answer wrote, so a later AI evaluation can move exactly that onto its own result. */
    val saved: SavedEffects? = null,
)

/**
 * What [PracticeRepository.analyzeAndSave] changed outside the attempt row: the day it counted the answer on, the
 * script's lastReviewedAt it wrote (null when the answer did not grade the script), and every error-notebook row
 * it touched as it was before and as it was written.
 */
data class SavedEffects(
    val epochDay: Long,
    val scriptReviewedAt: Long?,
    val notebook: Map<String, NotebookTouch>,
)

data class NotebookTouch(val before: ErrorPatternEntity?, val written: ErrorPatternEntity)

val appJson = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false }

class ScriptRepository(private val db: AppDatabase) {
    private val dao = db.dao()
    fun scripts() = dao.scriptsFlow()

    suspend fun saveStory(story: StoryEntity) = db.withTransaction {
        require(story.titleKo.isNotBlank() && !story.deleted)
        dao.insertStories(listOf(story))
    }

    suspend fun deleteStory(id: String) = db.withTransaction {
        val story = dao.story(id) ?: return@withTransaction
        dao.updateScripts(StoryMap.withoutStories(dao.scripts(), setOf(id)))
        if (story.id.startsWith("S")) {
            dao.insertStories(listOf(StoryEntity(id, "", "", "", "", deleted = true)))
        } else {
            dao.deleteStory(story)
        }
    }
    fun script(id: Long) = dao.scriptFlow(id)
    fun revisions(id: Long) = dao.revisionsFlow(id)

    suspend fun save(s: ScriptEntity): Long =
        if (s.id == 0L) dao.insertScript(s) else { dao.updateScript(s.copy(updatedAt = System.currentTimeMillis())); s.id }

    suspend fun delete(s: ScriptEntity) { dao.deleteRevisionsFor(s.id); dao.deleteSegmentsFor(s.id); dao.deleteScript(s) }

    /** Approving copies the revision into its version field and makes it the active study text. The original stays. */
    suspend fun approve(rev: ScriptRevisionEntity, makeActive: Boolean = true) = db.withTransaction {
        if (rev.status != RevisionStatus.PENDING.name || dao.revision(rev.id) != rev) return@withTransaction
        val s = dao.script(rev.scriptId) ?: return@withTransaction
        val v = ScriptVersion.of(rev.version)
        val updated = when (v) {
            ScriptVersion.NATURAL -> s.copy(natural = rev.text)
            ScriptVersion.IH_TARGET -> s.copy(ihTarget = rev.text)
            ScriptVersion.SHORT -> s.copy(shortVersion = rev.text)
            ScriptVersion.KEYWORDS -> s.copy(keywords = rev.text)
            ScriptVersion.SCENE, ScriptVersion.ORIGINAL -> s
        }.let { if (makeActive && v.becomesStudyTextOnApprove) it.copy(activeVersion = v.name) else it }
        dao.updateScript(updated.copy(updatedAt = System.currentTimeMillis()))
        dao.updateRevision(rev.copy(status = RevisionStatus.APPROVED.name))
    }

    suspend fun reject(rev: ScriptRevisionEntity) = db.withTransaction {
        if (rev.status == RevisionStatus.PENDING.name && dao.revision(rev.id) == rev) {
            dao.updateRevision(rev.copy(status = RevisionStatus.REJECTED.name))
        }
    }

    suspend fun setActive(s: ScriptEntity, v: ScriptVersion) = dao.updateScript(s.copy(activeVersion = v.name))

    /** [revisions] improvement versions waiting for approval; [glossary] new expression meanings that were added. */
    data class Improvement(val revisions: Int, val glossary: Int)

    suspend fun requestImprovement(s: ScriptEntity, coach: AiCoach, storyHints: String, glossary: GlossaryRepository? = null,
        sharedSentences: List<String> = emptyList()): Result<Improvement> {
        val r = coach.improveScript(ScriptInput(s.topic, s.question, s.original, storyHints, sharedSentences))
        return r.map { v ->
            val origin = if (coach.isRealAi) RevisionOrigin.AI_CLAUDE.name else RevisionOrigin.LOCAL.name
            val revs = buildList {
                if (v.natural.isNotBlank()) add(ScriptRevisionEntity(scriptId = s.id, version = ScriptVersion.NATURAL.name, text = v.natural, reasonKo = v.reasonKo, origin = origin))
                if (v.ihTarget.isNotBlank()) add(ScriptRevisionEntity(scriptId = s.id, version = ScriptVersion.IH_TARGET.name, text = v.ihTarget, reasonKo = v.reasonKo, origin = origin))
                if (v.short.isNotBlank()) add(ScriptRevisionEntity(scriptId = s.id, version = ScriptVersion.SHORT.name, text = v.short, reasonKo = "긴급 상황용 핵심 답변", origin = origin))
                if (v.keywords.isNotEmpty()) add(ScriptRevisionEntity(scriptId = s.id, version = ScriptVersion.KEYWORDS.name, text = v.keywords.joinToString("\n"), reasonKo = "말하는 순서대로 정리한 키워드", origin = origin))
            }
            dao.insertRevisions(revs)
            if (v.koreanMeaning.isNotBlank()) dao.updateScript(s.copy(koreanMeaning = v.koreanMeaning))
            val entries = glossary?.let {
                GlossaryGrowth.accept(v.glossary, it.current(), listOf(v.natural, v.ihTarget, v.short), s.original)
            }.orEmpty()
            Improvement(revs.size, glossary?.saveGenerated(s.id, entries, origin) ?: 0)
        }
    }

    /** Saves parsed scripts, keeps the raw import text, and links near-duplicates. */
    suspend fun importParsed(fileName: String, mime: String, raw: String, parsed: List<ParsedScript>): Int = db.withTransaction {
        val importId = dao.insertImport(ImportSourceEntity(fileName = fileName, mime = mime, rawText = raw.take(2_000_000), parsedCount = parsed.size))
        val today = LocalDate.now().toEpochDay()
        parsed.forEach { p ->
            dao.insertScript(
                ScriptEntity(
                    topic = p.topic, title = p.title, question = p.question, questionType = p.questionType.name,
                    original = p.answer, estSeconds = p.estSeconds, source = ContentSource.USER_IMPORT.name,
                    importId = importId, dueEpochDay = today,
                )
            )
        }
        relink()
        parsed.size
    }

    suspend fun relink() {
        val all = dao.scripts()
        val groups = DuplicateLinker.groups(all.map { DuplicateLinker.Item(it.id, it.question, it.original) })
        val changed = all.filter { groups[it.id] != it.linkedGroupId }.map { it.copy(linkedGroupId = groups[it.id]) }
        if (changed.isNotEmpty()) dao.updateScripts(changed)
    }
}

class PracticeRepository(private val db: AppDatabase) {
    private val dao = db.dao()

    data class Request(
        val script: ScriptEntity?,
        val topic: String,
        val question: String,
        val questionType: String,
        val mode: PracticeMode,
        val transcript: String,
        val captureMode: String,
        val audioPath: String?,
        val durationMs: Long,
        val pauses: PauseMetrics?,
        val transcriptFromDeviceStt: Boolean,
        val requiredTense: String? = null,
        /** Variation drill instruction shown with the question; passed to AI evaluation. */
        val mission: String? = null,
        val mockId: Long? = null,
        /** Target text used for comparison (study text, or a single sentence in shadowing). */
        val target: String? = null,
        /** v3: turn of an exam training session (SAIL conversation). */
        val trainingSessionId: Long? = null,
        val hotelStage: HotelStage? = null,
        /** Why the verbatim transcript was not used for an answer that should have had one (#25). Shown as a limit. */
        val captureNote: String? = null,
        val speakingReviewId: Long? = null,
        val missionQuestion: String? = null,
        val guidedRetry: Boolean = false,
        val diagnosticPractice: DiagnosticPractice? = null,
        val correctionExpressions: List<String> = emptyList(),
        val manualReview: Boolean = false,
    )

    /**
     * Analyses the answer, then saves the attempt, daily log, script mastery/SRS and error notebook in one
     * transaction so a crash cannot leave a half-written practice record.
     */
    suspend fun analyzeAndSave(req: Request, ai: AiCoach?, examEpochDay: Long?): AnalyzedAttempt {
        // The network call stays outside the transaction.
        val result = analyze(req, ai)
        return db.withTransaction { persist(req, result, examEpochDay) }
    }

    /** Explicitly confirm the displayed attempt. A repeat tap or a delayed AI response cannot advance it twice. */
    suspend fun completeScriptReview(req: Request, shown: AnalyzedAttempt, examEpochDay: Long?) = db.withTransaction {
        val attempt = checkNotNull(dao.attempt(shown.attempt.id))
        val script = checkNotNull(dao.script(checkNotNull(attempt.scriptId)))
        check(req.manualReview && req.script?.id == script.id && attempt.createdAt == shown.attempt.createdAt)
        val metrics = checkNotNull(AttemptMetrics.from(attempt))
        if (metrics.reviewCompleted == true) return@withTransaction
        check(metrics.reviewCompleted == false && attempt.metricsJson == shown.attempt.metricsJson &&
            attempt.feedbackJson == shown.attempt.feedbackJson && attempt.transcript == shown.attempt.transcript)
        val now = System.currentTimeMillis()
        val today = LocalDate.now().toEpochDay()
        val confirmed = metrics.copy(reviewCompleted = true)
        val updated = checkNotNull(scriptProgress(req.copy(script = script, transcript = attempt.transcript),
            shown.feedback, confirmed, today, examEpochDay))
        dao.updateAttempt(attempt.copy(metricsJson = appJson.encodeToString(AttemptMetrics.serializer(), confirmed)))
        dao.updateScript(updated.copy(lastReviewedAt = now))
        val log = dao.dailyLog(today) ?: DailyLogEntity(today)
        dao.upsertDailyLog(log.copy(scriptsReviewed = log.scriptsReviewed + 1))
    }

    suspend fun saveHotelAnswer(req: Request): List<PracticeAttemptEntity> {
        val stage = requireNotNull(req.hotelStage)
        val sessionId = requireNotNull(req.trainingSessionId)
        require(req.mode == PracticeMode.HOTEL_ROLEPLAY && req.topic == HotelRoleplay.TOPIC)
        require(req.question.isNotBlank() && req.questionType == stage.type)
        require(req.audioPath != null || req.transcript.isNotBlank())
        val result = analyze(req, ai = null)
        return db.withTransaction {
            val attempts = dao.hotelAttempts(sessionId)
            val saved = attempts.mapNotNull { decodeMetrics(it)?.hotelStage }.toSet()
            if (stage !in saved) {
                check(stage == HotelRoleplay.nextStage(saved)) { "Hotel role-play answers must be saved in order." }
                attempts + persist(req, result, examEpochDay = null).attempt
            } else attempts
        }
    }

    internal suspend fun saveDiagnosticAnswer(req: Request): PracticeAttemptEntity {
        val sessionId = requireNotNull(req.trainingSessionId)
        val type = QuestionType.of(req.questionType)
        require(req.mode == PracticeMode.DIAGNOSTIC && req.script == null && req.audioPath != null)
        require(req.transcript.isBlank() && req.captureMode == "RECORD_ONLY" && req.durationMs > 0)
        require(req.question in SpeakingDiagnostic.questions[type].orEmpty())
        val result = analyze(req, ai = null)
        return db.withTransaction {
            val answers = dao.diagnosticAttempts(sessionId)
            val saved = answers.firstOrNull { it.questionType == req.questionType }
            if (saved != null) return@withTransaction saved
            val next = SpeakingDiagnostic.types.firstOrNull { task -> answers.none { it.questionType == task.name } }
            check(type == next) { "Diagnostic questions must be answered in order." }
            persist(req, result, examEpochDay = null).attempt
        }
    }

    internal suspend fun saveDiagnosticTranscript(
        original: PracticeAttemptEntity,
        transcript: String,
    ): PracticeAttemptEntity? = db.withTransaction {
        val current = dao.diagnosticAttempt(original.id) ?: return@withTransaction null
        if (current != original) return@withTransaction null
        val metrics = checkNotNull(AttemptMetrics.from(current))
        val discourse = DiscourseAnalyzer.analyze(VerbatimMarkup.parse(transcript).clean)
        val saved = current.copy(
            transcript = transcript,
            captureMode = CAPTURE_CLOUD_STT,
            wordCount = discourse.wordCount,
            wpm = FeedbackComposer.wpm(discourse.wordCount, current.speechMs, current.durationMs),
            metricsJson = appJson.encodeToString(AttemptMetrics.serializer(), metrics.copy(discourse = discourse, diagnostic = null)),
        )
        dao.updateAttempt(saved)
        saved
    }

    internal suspend fun saveDiagnosticReport(original: PracticeAttemptEntity, report: DiagnosticReport): Boolean = db.withTransaction {
        val current = dao.diagnosticAttempt(original.id) ?: return@withTransaction false
        if (current != original) return@withTransaction false
        val metrics = checkNotNull(AttemptMetrics.from(current))
        dao.updateAttempt(current.copy(
            metricsJson = appJson.encodeToString(AttemptMetrics.serializer(), metrics.copy(diagnostic = report)),
        ))
        true
    }

    companion object {
        /** Shorter answers are not sent to the AI: there is too little to evaluate. */
        internal const val AI_MIN_WORDS = 5

        // The screen retains the original recording request. After a successful transcription,
        // retry only the evaluation, even if the audio is gone or audio consent has changed.
        internal fun evaluationRequest(original: Request, saved: AnalyzedAttempt): Request {
            val attempt = saved.attempt
            if (original.transcript.isNotBlank() || attempt.transcript.isBlank() ||
                attempt.captureMode != CAPTURE_CLOUD_STT) return original
            return original.copy(
                transcript = attempt.transcript, captureMode = CAPTURE_CLOUD_STT,
                transcriptFromDeviceStt = false, captureNote = null,
            )
        }

        /** True when [saved] is a recording kept without text, to be transcribed when the learner asks. */
        fun needsTranscript(saved: AnalyzedAttempt): Boolean =
            saved.attempt.transcript.isBlank() && saved.attempt.audioPath != null

        /**
         * True when [saved] was analysed locally and the AI can take it further: a recording still to transcribe, or
         * a transcript long enough for an AI evaluation (same rule as [analyze]).
         */
        fun canEvaluateWithAi(saved: AnalyzedAttempt): Boolean =
            saved.feedback.source != "AI" && (needsTranscript(saved) ||
                saved.metrics.discourse.wordCount >= AI_MIN_WORDS && saved.feedback.errors.none { it.key == "question_echo" })

        /**
         * Why the result card cannot offer the AI for [saved], in words for the learner, or null when it can (or the
         * result already came from the AI). [aiOn]: AI use and text consent are on; [hasKey]: a Gemini key is saved;
         * [canTranscribe]: recordings can be transcribed.
         */
        fun aiUnavailableReason(saved: AnalyzedAttempt, aiOn: Boolean, hasKey: Boolean, canTranscribe: Boolean): String? = when {
            saved.feedback.source == "AI" -> null
            !aiOn -> "설정 → AI · Gemini에서 'AI 사용'과 '답변 텍스트 전송 동의'를 켜면 AI로 분석할 수 있습니다."
            !hasKey -> "설정 → AI · Gemini에 Gemini API 키를 저장하면 AI로 분석할 수 있습니다."
            needsTranscript(saved) ->
                if (canTranscribe) null else "설정에서 '녹음 파일을 Gemini로 전사'와 '원본 음성 외부 전송 동의'를 켜면 받아쓰고 분석할 수 있습니다."
            saved.feedback.errors.any { it.key == "question_echo" } -> "질문을 그대로 읽은 답변이라 AI로 분석하지 않습니다."
            saved.metrics.discourse.wordCount < AI_MIN_WORDS ->
                "인식된 단어가 ${saved.metrics.discourse.wordCount}개뿐이라 AI로 분석하지 않습니다. ${AI_MIN_WORDS}단어 이상 말하면 AI 분석 버튼이 나옵니다."
            else -> null
        }

        /**
         * The script's mastery and SRS step after this answer, starting from the script as it was before it
         * ([Request.script]). Null when the answer does not grade the script. lastReviewedAt is left to the caller.
         */
        internal fun scriptProgress(req: Request, feedback: Feedback, metrics: AttemptMetrics, today: Long, examEpochDay: Long?): ScriptEntity? {
            if (req.manualReview && metrics.reviewCompleted != true) return null
            val s = req.script?.takeIf { req.transcript.isNotBlank() } ?: return null
            val masteryScore = if (req.mode == PracticeMode.VARIATION) {
                feedback.relevance.takeIf { feedback.source == "AI" }?.let {
                    if (feedback.errors.any { error -> error.key in setOf("task_incomplete", "off_topic_response", "question_echo") }) 0 else it
                } ?: metrics.transfer?.score // Without AI the local transfer check grades the drill (it used to be skipped).
            } else {
                feedback.score
            } ?: return null
            val coverage = metrics.compare?.coverage
            val m = MasteryRules.apply(s.mastery, s.masteryScore, req.mode, coverage, masteryScore, metrics.transfer)
            val srs = SrsScheduler.next(s.srsStep, SrsScheduler.isSuccess(req.mode, coverage, masteryScore, metrics.transfer), today, examEpochDay)
            return s.copy(masteryState = m.state.name, masteryScore = m.score, srsStep = srs.step, dueEpochDay = srs.dueEpochDay)
        }

        /** The errors this answer adds to the repeated-error notebook, by notebook key. */
        internal fun notebookErrors(feedback: Feedback, metrics: AttemptMetrics): Map<String, com.opicih.coach.analysis.ErrorItem> =
            feedback.errors.takeIf { metrics.usableForIndependentAssessment }.orEmpty()
                .map { e -> e.copy(key = e.key.ifBlank { TextNormalizer.normalize(e.example).take(40) }) }
                .associateBy { it.key }

        /** Notebook keys to take back (one count each) and errors to add when [before] is replaced by [after]. */
        internal fun notebookChange(
            before: Map<String, com.opicih.coach.analysis.ErrorItem>,
            after: Map<String, com.opicih.coach.analysis.ErrorItem>,
        ): Pair<Set<String>, List<com.opicih.coach.analysis.ErrorItem>> =
            (before.keys - after.keys) to after.filterKeys { it !in before }.values.toList()

        internal fun ScriptEntity.sameProgress(other: ScriptEntity): Boolean =
            masteryState == other.masteryState && masteryScore == other.masteryScore && srsStep == other.srsStep && dueEpochDay == other.dueEpochDay

        /** Local analysis always runs; AI evaluation is attempted only when [ai] is a real AI and falls back on failure. */
        internal suspend fun analyze(req: Request, ai: AiCoach?): AnalyzedAttempt {
            // A verbatim transcript carries [self-correction]/[abandoned] marks. Word counts, tenses and script comparison
            // use the text without them; the stored transcript and the AI keep the marks.
            val text = VerbatimMarkup.parse(req.transcript).clean
            val scoreKind = ScoreKind.of(req.mode)
            val discourse = DiscourseAnalyzer.analyze(text)
            val verbatim = req.captureMode == CAPTURE_CLOUD_STT && discourse.wordCount > 0
            val target = req.target ?: req.script?.studyText?.takeIf { req.mode.comparesToScript }
            val compare = target?.takeIf { text.isNotBlank() }?.let { ScriptComparator.compare(it, text, req.script?.keywordList().orEmpty()) }
            val input = AnalysisInput(
                req.questionType, target != null, text, discourse, req.pauses, compare, req.transcriptFromDeviceStt,
                req.requiredTense, scoreKind, req.question, req.mission, req.missionQuestion,
            )
            val composed = if (text.isBlank() && req.pauses != null && !req.transcriptFromDeviceStt) {
                FeedbackComposer.acousticOnly(req.pauses)
            } else {
                FeedbackComposer.compose(input)
            }
            // Transfer drills are judged as answers to the new question; the script only checks the story came back.
            val transfer = if ((req.mode == PracticeMode.RANDOM || req.mode == PracticeMode.VARIATION) && text.isNotBlank()) {
                val reuse = req.script?.studyText?.takeIf { it.isNotBlank() }?.let { study ->
                    compare?.coverage ?: ScriptComparator.compare(study, text).coverage
                }
                TransferCheck.of(input, reuse)
            } else {
                null
            }
            val local = composed.copy(limits = composed.limits + listOfNotNull(req.captureNote))
            var feedback = local
            var aiError: String? = null
            if (ai != null && ai.isRealAi && discourse.wordCount >= AI_MIN_WORDS && local.errors.none { it.key == "question_echo" }) {
                // 말하기 점수 모드에는 스크립트를 넘기지 않습니다. 넘기면 AI가 원문과 비슷한 답변에 높은 점수를 줄 수 있습니다.
                val aiTarget = target.takeIf { scoreKind == ScoreKind.MEMORIZATION }
                ai.evaluate(
                    EvalInput(
                        req.question, req.questionType, req.transcript, discourse, req.pauses, aiTarget, req.transcriptFromDeviceStt,
                        req.mission, req.captureMode, req.requiredTense, req.missionQuestion,
                    ),
                ).onSuccess { fb ->
                    val speaking = scoreKind == ScoreKind.SPEAKING
                    val errors = fb.errors.map { it.withCanonicalKey() }.filterNot { it.key == "abandoned_sentence" }
                    val taskFix = errors.firstNotNullOfOrNull { it.taskCorrection(req.transcript) }.takeIf { speaking }
                    feedback = fb.copy(
                        score = if (speaking) local.score else fb.score,
                        scoreMeasured = if (speaking) local.scoreMeasured else fb.scoreMeasured,
                        fixes = if (taskFix == null) fb.fixes else
                            (listOf(taskFix) + fb.fixes.filterNot { it.better == taskFix.better }).take(3),
                        retryMission = taskFix?.better ?: fb.retryMission,
                        limits = local.limits.filterNot { it == FeedbackComposer.LOCAL_RELEVANCE_LIMIT },
                        errors = errors,
                        abandonedSentences = fb.abandonedSentences.takeIf { verbatim },
                        selfCorrections = fb.selfCorrections.takeIf { verbatim },
                    )
                }.onFailure { aiError = it.message }
            }
            // The error notebook is built from the same read of the transcript as the counts.
            val errorAnalysis = ErrorCounts.analyze(req.transcript, verbatim, feedback)
            feedback = feedback.copy(errors = (feedback.errors + errorAnalysis.notebook).distinctBy { it.key })
            val metrics = AttemptMetrics(
                discourse, req.pauses, compare, errorAnalysis.counts,
                local.score.takeIf { local.scoreMeasured }, speakingFlow = scoreKind == ScoreKind.SPEAKING,
                transfer = transfer,
                hotelStage = req.hotelStage,
                guidedRetry = req.guidedRetry,
                diagnosticPractice = req.diagnosticPractice,
                usedCorrection = CorrectionExpressions.matched(req.correctionExpressions, text),
                reviewCompleted = if (req.manualReview) false else null,
            )
            val speechMs = req.pauses?.speechMs ?: 0L
            val attempt = PracticeAttemptEntity(
                scriptId = req.script?.id, topic = req.topic, questionText = req.question, questionType = req.questionType,
                mode = req.mode.name, transcript = req.transcript, captureMode = req.captureMode, audioPath = req.audioPath,
                durationMs = req.durationMs, speechMs = speechMs, longPauseCount = req.pauses?.longPauseCount ?: 0,
                wordCount = discourse.wordCount, wpm = FeedbackComposer.wpm(discourse.wordCount, speechMs, req.durationMs),
                coverage = compare?.coverage, score = feedback.score,
                metricsJson = appJson.encodeToString(AttemptMetrics.serializer(), metrics),
                feedbackJson = appJson.encodeToString(Feedback.serializer(), feedback),
                feedbackSource = feedback.source, mockId = req.mockId, trainingSessionId = req.trainingSessionId,
            )
            return AnalyzedAttempt(attempt, feedback, metrics, previous = null, aiError = aiError)
        }
    }

    private suspend fun persist(req: Request, result: AnalyzedAttempt, examEpochDay: Long?): AnalyzedAttempt {
        val (attempt, feedback, metrics) = result
        val previous = dao.recentForQuestion(req.question, req.mode.name).firstOrNull()
        val id = dao.insertAttempt(attempt)
        if (req.mode == PracticeMode.FREE && req.speakingReviewId != null && (attempt.wordCount > 0 || attempt.speechMs > 0)) {
            dao.finishSpeakingReview(req.speakingReviewId, req.question, ExamRepository.nowKst().toLocalDate().toEpochDay())
        }

        // Daily log: real speaking time, not app-open time.
        val today = LocalDate.now().toEpochDay()
        val log = dao.dailyLog(today) ?: DailyLogEntity(today)
        dao.upsertDailyLog(
            log.copy(
                speakingMs = log.speakingMs + attempt.effectiveSpeechMs,
                attempts = log.attempts + 1,
                scriptsReviewed = log.scriptsReviewed + if (req.script != null && !req.manualReview) 1 else 0,
                mockDone = log.mockDone || req.mode == PracticeMode.MOCK,
            )
        )

        // Script mastery + SRS
        val reviewedAt = scriptProgress(req, feedback, metrics, today, examEpochDay)?.let {
            val at = System.currentTimeMillis()
            dao.updateScript(it.copy(lastReviewedAt = at))
            at
        }

        // Repeated error notebook
        val notebook = notebookErrors(feedback, metrics).mapValues { (_, e) -> addToNotebook(e) }
        return result.copy(
            attempt = attempt.copy(id = id), previous = previous, metrics = metrics,
            saved = SavedEffects(today, reviewedAt, notebook),
        )
    }

    private suspend fun addToNotebook(e: com.opicih.coach.analysis.ErrorItem): NotebookTouch {
        val existing = dao.error(e.key)
        val written = existing?.copy(count = existing.count + 1, lastSeen = System.currentTimeMillis(), example = e.example.ifBlank { existing.example })
            ?: ErrorPatternEntity(key = e.key, category = e.category.ifBlank { "GRAMMAR" }, example = e.example, correction = e.correction)
        dao.upsertError(written)
        return NotebookTouch(existing, written)
    }

    /**
     * Runs the Gemini work the learner asked for on an answer that [analyzeAndSave] already stored with local
     * analysis only. An answer saved as a recording without text (see CapturePolicy.forSpeakingPractice) is first
     * transcribed verbatim with [transcriber]; then the AI evaluates it. The record is replaced by the new result, and
     * what the local result already changed is moved onto it: the attempt (transcript, counts, score, metrics), the
     * error notebook and the script's mastery/SRS step.
     *
     * [req] and [examEpochDay] must be the ones the answer was saved with. The script is changed only while it still
     * holds what this answer's save left there (same lastReviewedAt), so a later practice of the same script is never
     * overwritten; its new step is counted on the day the answer was saved.
     *
     * When a transcription succeeded but the AI evaluation did not, the transcript and the local result are still
     * saved and the AI error is returned in [AnalyzedAttempt.aiError].
     *
     * @return the updated result, or a failure (nothing is changed then). Null when the record was deleted or its
     * analysis changed since it was shown.
     */
    suspend fun evaluateSavedWithAi(
        req: Request,
        saved: AnalyzedAttempt,
        ai: AiCoach,
        transcriber: Transcriber?,
        examEpochDay: Long?,
    ): Result<AnalyzedAttempt?> {
        // Network calls stay outside the transaction.
        val prepared = evaluationRequest(req, saved)
        val transcribed = prepared.transcript.isBlank()
        val full = if (transcribed) {
            val audio = req.audioPath?.let { java.io.File(it) }?.takeIf { it.exists() }
                ?: return Result.failure(IllegalStateException("녹음 파일이 없어 받아쓸 수 없습니다."))
            val t = transcriber ?: return Result.failure(IllegalStateException("설정에서 녹음 전사와 음성 외부 전송 동의를 켜야 받아쓸 수 있습니다."))
            val text = t.transcribe(audio).getOrElse { return Result.failure(it) }
            if (text.isBlank()) return Result.failure(IllegalStateException("녹음에서 영어 문장을 받아쓰지 못했습니다."))
            prepared.copy(transcript = text, captureMode = CAPTURE_CLOUD_STT, transcriptFromDeviceStt = false, captureNote = null)
        } else prepared
        val fresh = analyze(full, ai)
        if (!transcribed && fresh.feedback.source != "AI") {
            return Result.failure(IllegalStateException(fresh.aiError ?: "이 답변은 AI로 분석할 수 없습니다."))
        }
        return Result.success(db.withTransaction {
            val current = dao.attempt(saved.attempt.id) ?: return@withTransaction null
            // Other columns (review date, audio clean-up) may change meanwhile; only the analysis must be the one shown.
            if (current.transcript != saved.attempt.transcript || current.feedbackJson != saved.attempt.feedbackJson ||
                current.metricsJson != saved.attempt.metricsJson) return@withTransaction null
            // Records written after the save (coaching evidence, diagnostic report) are not part of the analysis.
            val stored = AttemptMetrics.from(current)
            val metrics = fresh.metrics.copy(coaching = stored?.coaching, diagnostic = stored?.diagnostic)
            val updated = current.copy(
                transcript = fresh.attempt.transcript, captureMode = fresh.attempt.captureMode,
                wordCount = fresh.attempt.wordCount, wpm = fresh.attempt.wpm, coverage = fresh.attempt.coverage,
                score = fresh.feedback.score,
                metricsJson = appJson.encodeToString(AttemptMetrics.serializer(), metrics),
                feedbackJson = appJson.encodeToString(Feedback.serializer(), fresh.feedback),
                feedbackSource = fresh.feedback.source,
            )
            dao.updateAttempt(updated)

            val effects = saved.saved
            val before = req.script
            if (!req.manualReview && effects != null && before != null) {
                val now = dao.script(before.id)
                val untouched = now != null && now.lastReviewedAt == (effects.scriptReviewedAt ?: before.lastReviewedAt)
                if (untouched) {
                    val target = scriptProgress(full, fresh.feedback, metrics, effects.epochDay, examEpochDay)
                    when {
                        target != null -> dao.updateScript(checkNotNull(now).copy(
                            masteryState = target.masteryState, masteryScore = target.masteryScore,
                            srsStep = target.srsStep, dueEpochDay = target.dueEpochDay,
                            lastReviewedAt = effects.scriptReviewedAt ?: System.currentTimeMillis(),
                        ))
                        // The local result graded the script but the new one does not: put back what it replaced.
                        effects.scriptReviewedAt != null -> dao.updateScript(checkNotNull(now).copy(
                            masteryState = before.masteryState, masteryScore = before.masteryScore,
                            srsStep = before.srsStep, dueEpochDay = before.dueEpochDay, lastReviewedAt = before.lastReviewedAt,
                        ))
                    }
                }
            }

            val (removed, added) = notebookChange(notebookErrors(saved.feedback, saved.metrics), notebookErrors(fresh.feedback, metrics))
            removed.forEach { key -> takeBackFromNotebook(key, effects?.notebook?.get(key)) }
            added.forEach { addToNotebook(it) }
            fresh.copy(attempt = updated, previous = saved.previous, metrics = metrics, saved = null)
        })
    }

    /**
     * Takes back one occurrence of [key] that a local result added. When nothing touched the row since, its
     * lastSeen and example go back to what they were, so an error the AI rejected does not look recent.
     */
    private suspend fun takeBackFromNotebook(key: String, touch: NotebookTouch?) {
        val existing = dao.error(key) ?: return
        val before = touch?.before
        when {
            existing.count <= 1 -> dao.deleteError(existing)
            before != null && existing.lastSeen == touch.written.lastSeen && existing.count == touch.written.count ->
                dao.upsertError(existing.copy(count = existing.count - 1, lastSeen = before.lastSeen, example = before.example))
            else -> dao.upsertError(existing.copy(count = existing.count - 1))
        }
    }

    suspend fun morningItems(today: Long, glossary: Glossary): List<MorningItem> = db.withTransaction {
        val pool = MorningRoutineBuilder.pool(dao.scripts(), glossary, dao.chunks())
        val items = MorningRoutineBuilder.build(pool, today)
        val newCards = items.map { it.chunk }.filter { it.id == 0L }.distinct()
        val ids = newCards.zip(dao.insertChunks(newCards)).toMap()
        items.map { item -> ids[item.chunk]?.let { item.copy(chunk = item.chunk.copy(id = it)) } ?: item }
    }

    suspend fun saveMorningReview(review: MorningReviewEntity, finishesRoutine: Boolean) = db.withTransaction {
        val chunk = checkNotNull(dao.chunk(review.chunkId))
        val change = MorningReviewRules.change(chunk, dao.morningReviews(chunk.id), review) ?: return@withTransaction
        if (change.isFirstRating) {
            dao.insertMorningReview(change.review)
            dao.ensureDailyLog(DailyLogEntity(review.reviewedDay))
            dao.applyMorningProgress(review.reviewedDay, finishesRoutine)
        } else {
            dao.updateMorningReview(change.review)
        }
        dao.updateChunk(change.chunk)
    }

    /**
     * Deletes one practice record (e.g. a test recording) with its audio file and takes its speaking time out of
     * that day's log. Script mastery / review dates already changed by it are left as they are.
     */
    suspend fun deleteAttempt(a: PracticeAttemptEntity) {
        a.audioPath?.let { runCatching { java.io.File(it).delete() } }
        val day = java.time.Instant.ofEpochMilli(a.createdAt).atZone(java.time.ZoneId.systemDefault()).toLocalDate().toEpochDay()
        db.withTransaction {
            dao.deleteAttempt(a)
            dao.dailyLog(day)?.let { dao.upsertDailyLog(com.opicih.coach.learning.ProgressCalculator.withoutAttempt(it, a)) }
        }
    }

    fun decodeMetrics(a: PracticeAttemptEntity): AttemptMetrics? = AttemptMetrics.from(a)
}
