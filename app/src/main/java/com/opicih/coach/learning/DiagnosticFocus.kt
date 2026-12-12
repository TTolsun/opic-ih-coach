package com.opicih.coach.learning

import com.opicih.coach.data.db.PracticeAttemptEntity
import com.opicih.coach.data.db.QuestionType
import com.opicih.coach.data.prefs.LearnerGrade
import com.opicih.coach.data.prefs.LearnerProfile
import com.opicih.coach.data.repo.AttemptMetrics

@kotlinx.serialization.Serializable
data class DiagnosticPractice(val answerId: Long, val criterion: DiagnosticCriterion)

/** One practice suggestion backed by an applicable observation in a completed session. */
data class DiagnosticFocus(
    val answerId: Long,
    val criterion: DiagnosticCriterion,
    val type: QuestionType,
    val status: DiagnosticStatus,
    val quote: String,
) {
    val practice get() = DiagnosticPractice(answerId, criterion)

    fun instruction(profile: LearnerProfile): String {
        val firstStep = minOf(profile.current.next(), profile.target) <= LearnerGrade.IM2
        return when (criterion) {
            DiagnosticCriterion.TASK -> if (firstStep) "첫 문장에서 질문에 답하고 예를 하나 들어 보세요."
                else "질문에서 요청한 내용을 하나씩 짚고 구체적인 예를 들어 보세요."
            DiagnosticCriterion.CONNECTION -> if (firstStep) "답에 이유를 한 문장 덧붙여 보세요."
                else "첫 문장에 이유와 예시를 이어 한 문단으로 말해 보세요."
            DiagnosticCriterion.TIME -> if (type == QuestionType.COMPARISON) "예전 모습과 지금 모습을 시제를 바꿔 비교해 보세요."
                else if (firstStep) "그때 한 일을 과거 시제로 두 문장 말해 보세요."
                else "무슨 일이 있었고 어떻게 끝났는지 과거 시제로 이어 보세요."
            DiagnosticCriterion.DELIVERY -> if (firstStep) "막힌 부분을 쉬운 말로 바꿔 문장을 끝내 보세요."
                else "막힌 부분을 다른 표현으로 설명하고 원래 이야기로 돌아가 보세요."
        }
    }

    companion object {
        fun observations(answer: PracticeAttemptEntity): List<DiagnosticFocus> {
            val report = AttemptMetrics.from(answer)?.diagnostic ?: return emptyList()
            if (report.rubricVersion != SpeakingDiagnostic.RUBRIC_VERSION) return emptyList()
            val type = QuestionType.entries.find { it.name == answer.questionType } ?: return emptyList()
            val checked = SpeakingDiagnostic.validate(type, answer.transcript, report.evaluator, report.observations)
            return checked.observations.mapNotNull { (criterion, observation) ->
                val quote = observation.quote ?: return@mapNotNull null
                when (observation.status) {
                    DiagnosticStatus.NOT_OBSERVED, DiagnosticStatus.PARTIAL ->
                        DiagnosticFocus(answer.id, criterion, type, observation.status, quote)
                    else -> null
                }
            }
        }
    }
}
