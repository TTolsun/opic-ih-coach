package com.opicih.coach.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.opicih.coach.analysis.TextNormalizer
import com.opicih.coach.analysis.VerbatimMarkup
import com.opicih.coach.data.db.QuestionType
import com.opicih.coach.data.db.StoryEntity
import com.opicih.coach.learning.QuestionItem
import com.opicih.coach.learning.StoryPractice
import com.opicih.coach.ui.LocalContainer
import com.opicih.coach.ui.components.SectionCard
import com.opicih.coach.ui.theme.EnglishReading
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun StoryPracticeScreen(id: String, onDone: () -> Unit) {
    val c = LocalContainer.current
    val loaded by produceState<Pair<StoryEntity?, List<String>>?>(null, id) {
        value = withContext(Dispatchers.Default) {
            c.dao.story(id) to StoryPractice.questions(id, c.dao.scripts(), c.dao.questions())
        }
    }
    val (item, questions) = loaded ?: return CircularProgressIndicator()
    val story = item ?: return Text("이야기를 찾을 수 없어요.", Modifier.padding(16.dp))
    val vm: SpeakingViewModel = viewModel { SpeakingViewModel(c, c.newSpeakingCapture()) }
    val ui by vm.ui.collectAsStateWithLifecycle()
    var firstQuestion by rememberSaveable(id) { mutableStateOf(questions.first()) }
    var secondQuestion by rememberSaveable(id) { mutableStateOf(questions[1]) }
    var first by rememberSaveable(id) { mutableStateOf("") }
    var second by rememberSaveable(id) { mutableStateOf("") }
    var choosing by rememberSaveable(id) { mutableStateOf(false) }
    val step = when {
        first.isEmpty() -> SceneStep.FIRST
        second.isEmpty() -> SceneStep.SECOND
        else -> SceneStep.DONE
    }
    val question = if (step == SceneStep.FIRST) firstQuestion else secondQuestion
    val scroll = rememberScrollState()
    LaunchedEffect(step, question) {
        scroll.scrollTo(0)
        if (step != SceneStep.DONE) {
            vm.openSceneTurn(step, QuestionItem(story.titleKo, question, QuestionType.PAST_EXPERIENCE.name,
                "이야기 돌려 말하기", storyPractice = true))
        }
    }
    LaunchedEffect(ui.result?.attempt?.id) {
        val attempt = ui.result?.attempt ?: return@LaunchedEffect
        if (attempt.questionText != question) return@LaunchedEffect
        if (step == SceneStep.FIRST) first = attempt.transcript
        if (step == SceneStep.SECOND) second = attempt.transcript
    }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(vm, owner) {
        val listener = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) { vm.onBackground(); vm.stopAudio() }
        }
        owner.lifecycle.addObserver(listener)
        onDispose { owner.lifecycle.removeObserver(listener); vm.stopAudio() }
    }

    Column(Modifier.fillMaxSize().imePadding().verticalScroll(scroll).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(story.titleKo, style = MaterialTheme.typography.titleLarge)
        if (step == SceneStep.DONE) {
            if (TextNormalizer.normalize(VerbatimMarkup.parse(first).clean) == TextNormalizer.normalize(VerbatimMarkup.parse(second).clean)) {
                Text("두 답변이 같아요. 두 번째 질문에 맞게 첫 문장을 바꿔 보세요.")
            }
            StoryAnswer("첫 질문", firstQuestion, first)
            StoryAnswer("바뀐 질문", secondQuestion, second)
            Button(onClick = onDone, modifier = Modifier.fillMaxWidth()) { Text("연습 마치기") }
        } else {
            val ready = ui.phase == Phase.IDLE && ui.question?.text == question
            SectionCard(title = if (step == SceneStep.FIRST) "1 / 2 · 첫 질문" else "2 / 2 · 같은 경험으로 답하기") {
                Text(question, style = EnglishReading)
                Row {
                    TextButton(enabled = ready, onClick = { vm.playQuestion() }) { Text("질문 듣기") }
                    TextButton(enabled = ready && !vm.hasPendingRecording, onClick = { choosing = true }) { Text("질문 바꾸기") }
                }
            }
            if (story.summary.isNotBlank() || listOf(story.whenKo, story.eventKo, story.resultKo).any { !it.isNullOrBlank() }) {
                SectionCard(title = "이야기 힌트", collapsible = true, initiallyExpanded = false) { StoryDetails(story) }
            }
            SceneAnswerControls(vm, ui, step, ready = ui.question?.text == question)
        }
    }
    if (choosing) {
        AlertDialog(
            onDismissRequest = { choosing = false },
            title = { Text("과거 경험 질문 선택") },
            text = {
                LazyColumn {
                    items(questions.filter { it != firstQuestion && it != secondQuestion }) { choice ->
                        TextButton(onClick = {
                            if (step == SceneStep.FIRST) firstQuestion = choice else secondQuestion = choice
                            choosing = false
                        }) { Text(choice) }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { choosing = false }) { Text("닫기") } },
        )
    }
}

@Composable
private fun StoryAnswer(title: String, question: String, raw: String) {
    val feedback = remember(question, raw) { StoryPractice.feedback(question, raw) }
    SectionCard(title = title) {
        Text(question, style = MaterialTheme.typography.labelLarge)
        Text(VerbatimMarkup.parse(raw).clean, style = EnglishReading)
        val errors = feedback.tenseErrors?.let { "시제 오류 ${it}회" } ?: "시제 판단 보류"
        Text("${feedback.sentences}문장 · 과거형 ${feedback.pastForms}개 · $errors", style = MaterialTheme.typography.titleSmall)
        if (feedback.pastForms == 0) {
            Text("과거형을 찾지 못했어요. 그때 한 일을 과거형으로 말해 보세요.")
        }
        if (feedback.connection == null) {
            Text("질문에 연결되는 표현을 찾지 못했어요. 질문의 핵심 단어를 넣어 보세요.")
        } else {
            Text("질문에 연결한 표현", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            Text("“${feedback.connection}”")
        }
    }
}
