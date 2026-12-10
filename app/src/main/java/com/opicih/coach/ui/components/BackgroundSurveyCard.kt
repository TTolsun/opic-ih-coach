package com.opicih.coach.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp

@Composable
fun BackgroundSurveyCard() {
    SectionCard(title = "내 OPIc 배경설문", collapsible = true, initiallyExpanded = false) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SurveyGroup("기본 설정", "일 경험 없음\n학생 아님\n수강 후 5년 이상 지남\n개인주택이나 아파트에 홀로 거주")
            SurveyGroup("여가 활동", "영화 보기 · 공원 가기 · 공연 보기 · TV 시청하기 · 콘서트 보기")
            SurveyGroup("취미 및 관심사", "음악 감상하기")
            SurveyGroup("운동", "걷기 · 조깅 · 운동을 전혀 하지 않음")
            SurveyGroup("휴가 및 여행", "집에서 보내는 휴가 · 국내여행 · 해외여행")
        }
    }
}

@Composable
private fun SurveyGroup(title: String, answers: String) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
        Text(answers, style = MaterialTheme.typography.bodyMedium)
    }
}
