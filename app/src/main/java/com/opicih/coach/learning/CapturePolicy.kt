package com.opicih.coach.learning

import com.opicih.coach.data.db.PracticeMode
import com.opicih.coach.data.prefs.CaptureMode
import com.opicih.coach.data.prefs.Settings

/** `PracticeAttemptEntity.captureMode`에 저장되는, 녹음을 Gemini로 원문 그대로 전사한 답변의 표기. */
const val CAPTURE_CLOUD_STT = "CLOUD_STT"

/**
 * 이번 답변을 어떻게 캡처할지. [note]는 원문 그대로 전사를 못 쓴 이유로, 결과 카드의 측정 한계에 표시됩니다.
 * [transcribeOnRequest]이면 녹음만 저장하고, Gemini 전사와 평가는 학습자가 결과 화면에서 요청할 때 실행합니다.
 */
data class CaptureChoice(
    val mode: CaptureMode,
    val verbatim: Boolean,
    val note: String? = null,
    val transcribeOnRequest: Boolean = false,
)

/**
 * 즉석 답변(자유 발화, 모의시험, 틀 붙이기, 문단 사다리)은 기본이 녹음 + 원문 그대로 전사입니다.
 * 기기 음성 인식은 문법을 고치고 필러를 지워서, IM1과 IM3를 가르는 시제 오류와 중단 문장이 보이지 않기 때문입니다.
 * 음성을 외부로 보내므로 설정의 전사 켜기와 음성 외부 전송 동의, 키가 모두 있을 때만 자동으로 씁니다.
 * 스크립트를 보고 하는 연습과 SAIL 대화는 사용자가 고른 캡처 방식을 그대로 따릅니다.
 */
object CapturePolicy {
    private val DIAGNOSTIC_MODES = setOf(PracticeMode.FREE, PracticeMode.MOCK, PracticeMode.FRAME_ATTACH, PracticeMode.PARAGRAPH_LADDER)

    fun isDiagnostic(mode: PracticeMode): Boolean = mode in DIAGNOSTIC_MODES

    /** 스크립트를 재현하는 연습. 목표가 내용 재현이라 기기 음성 인식 텍스트로 충분하고, 바로 채점합니다. */
    val RECALL_MODES = setOf(PracticeMode.READ_LISTEN, PracticeMode.SHADOWING, PracticeMode.FILL_BLANK, PracticeMode.KEYWORD, PracticeMode.BLIND)

    /** 즉석 답변. 시제 오류와 필러를 원문 그대로 받아 적어야 해서 녹음을 남기고, Gemini 전사는 요청할 때만 합니다. */
    val ON_REQUEST_MODES = setOf(PracticeMode.RANDOM, PracticeMode.VARIATION, PracticeMode.FREE, PracticeMode.FRAME_ATTACH, PracticeMode.PARAGRAPH_LADDER)

    const val ON_REQUEST_NOTE = "녹음만 저장했습니다. 받아쓰기와 평가는 'AI로 받아쓰고 분석하기'를 누르면 Gemini로 실행합니다."

    /**
     * 말하기 연습 화면의 캡처. 녹음을 멈출 때 Gemini를 부르지 않습니다.
     * 재현 연습은 기기 음성 인식으로 바로 점수를 내고, 즉석 답변은 녹음만 저장해 두었다가 요청하면 Gemini로 전사합니다.
     * 전사를 쓸 수 없는 설정이면(동의·키 없음) 즉석 답변은 [choose]와 같이 사용자가 고른 방식을 따릅니다.
     */
    fun forSpeakingPractice(mode: PracticeMode, s: Settings, hasGeminiKey: Boolean): CaptureChoice {
        if (mode in RECALL_MODES) return CaptureChoice(CaptureMode.LIVE_STT, verbatim = false)
        val chosen = choose(mode, s, hasGeminiKey)
        if (mode !in ON_REQUEST_MODES) return chosen
        val cloudReady = s.cloudSttEnabled && s.audioUploadConsent && hasGeminiKey
        return if (cloudReady) CaptureChoice(CaptureMode.RECORD_ONLY, verbatim = true, note = ON_REQUEST_NOTE, transcribeOnRequest = true) else chosen
    }

    fun choose(mode: PracticeMode, s: Settings, hasGeminiKey: Boolean): CaptureChoice {
        val cloudReady = s.cloudSttEnabled && s.audioUploadConsent && hasGeminiKey
        if (!isDiagnostic(mode)) return CaptureChoice(s.captureMode, verbatim = s.captureMode == CaptureMode.RECORD_ONLY && cloudReady)
        if (cloudReady) return CaptureChoice(CaptureMode.RECORD_ONLY, verbatim = true)
        val reason = when {
            !s.cloudSttEnabled -> "설정에서 녹음 전사를 켜지 않았습니다"
            !s.audioUploadConsent -> "음성 외부 전송에 동의하지 않았습니다"
            else -> "Gemini 키가 없습니다"
        }
        return CaptureChoice(s.captureMode, verbatim = false, note = "원문 그대로 전사를 쓰지 않았습니다: $reason.")
    }
}
