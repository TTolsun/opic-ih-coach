package com.opicih.coach.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.opicih.coach.data.db.StoryEntity
import com.opicih.coach.ui.LocalContainer
import com.opicih.coach.ui.components.SectionCard
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun StoryBankScreen(onPractice: (String) -> Unit) {
    val c = LocalContainer.current
    val stored by remember(c) { c.dao.storiesFlow() }.collectAsStateWithLifecycle(initialValue = null)
    val stories = stored ?: return CircularProgressIndicator()
    val scope = rememberCoroutineScope()
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    var deleting by rememberSaveable { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    fun saveChange(change: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            try {
                change()
                editing = null
                deleting = null
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                error = "변경 사항을 저장하지 못했어요. 다시 시도해 주세요."
            } finally {
                busy = false
            }
        }
    }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Button(onClick = { error = null; editing = "" }, modifier = Modifier.fillMaxWidth()) { Text("이야기 추가") }
        }
        if (stories.isEmpty()) item { Text("저장한 이야기가 없어요.") }
        items(stories.sortedByDescending { it.id.startsWith("U") }, key = { it.id }) { story ->
            SectionCard(title = story.titleKo) {
                if (story.reusableFor.isNotBlank()) {
                    Text(story.reusableFor, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
                }
                StoryDetails(story)
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    FilledTonalButton(onClick = { onPractice(story.id) }) { Text("돌려 말하기") }
                    TextButton(onClick = { error = null; editing = story.id }) { Text("수정") }
                    TextButton(onClick = { error = null; deleting = story.id }) {
                        Text("삭제", color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
    }
    editing?.let { id ->
        val story = if (id.isEmpty()) null else stories.find { it.id == id } ?: return@let
        StoryEditor(story, busy, error, onClose = { editing = null }) { updated ->
            saveChange { c.scripts.saveStory(updated) }
        }
    }
    stories.find { it.id == deleting }?.let { story ->
        AlertDialog(
            onDismissRequest = { if (!busy) deleting = null },
            title = { Text("‘${story.titleKo}’ 이야기를 삭제할까요?") },
            text = { Text(error ?: "연결된 대본은 남고 이야기와의 연결은 끊어집니다. 삭제한 이야기는 되돌릴 수 없습니다.") },
            confirmButton = {
                TextButton(enabled = !busy, onClick = { saveChange { c.scripts.deleteStory(story.id) } }) {
                    Text("삭제", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(enabled = !busy, onClick = { deleting = null }) { Text("취소") } },
        )
    }
}

@Composable
internal fun StoryDetails(story: StoryEntity) {
    if (story.summary.isNotBlank()) Text(story.summary)
    listOf("언제" to story.whenKo, "무슨 일" to story.eventKo, "결과" to story.resultKo).forEach { (label, value) ->
        if (!value.isNullOrBlank()) Text("$label · $value", style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun StoryEditor(story: StoryEntity?, busy: Boolean, error: String?, onClose: () -> Unit, onSave: (StoryEntity) -> Unit) {
    val id = rememberSaveable { story?.id ?: "U${UUID.randomUUID()}" }
    var title by rememberSaveable { mutableStateOf(story?.titleKo.orEmpty()) }
    var summary by rememberSaveable { mutableStateOf(story?.summary.orEmpty()) }
    var time by rememberSaveable { mutableStateOf(story?.whenKo.orEmpty()) }
    var event by rememberSaveable { mutableStateOf(story?.eventKo.orEmpty()) }
    var result by rememberSaveable { mutableStateOf(story?.resultKo.orEmpty()) }
    var topics by rememberSaveable { mutableStateOf(story?.reusableFor.orEmpty()) }
    AlertDialog(
        onDismissRequest = { if (!busy) onClose() },
        title = { Text(if (story == null) "이야기 추가" else "이야기 수정") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(title, { title = it }, Modifier.fillMaxWidth(), label = { Text("제목 (필수)") }, singleLine = true)
                OutlinedTextField(summary, { summary = it }, Modifier.fillMaxWidth(), label = { Text("한국어 요약") })
                OutlinedTextField(time, { time = it }, Modifier.fillMaxWidth(), label = { Text("언제") })
                OutlinedTextField(event, { event = it }, Modifier.fillMaxWidth(), label = { Text("무슨 일이 있었나요?") })
                OutlinedTextField(result, { result = it }, Modifier.fillMaxWidth(), label = { Text("결과") })
                OutlinedTextField(topics, { topics = it }, Modifier.fillMaxWidth(), label = { Text("쓸 수 있는 주제") })
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(enabled = title.isNotBlank() && !busy, onClick = {
                val original = story ?: StoryEntity(id, "", "", "user", "")
                onSave(original.copy(titleKo = title.trim(), summary = summary.trim(), reusableFor = topics.trim(),
                    whenKo = time.trim().ifBlank { null }, eventKo = event.trim().ifBlank { null },
                    resultKo = result.trim().ifBlank { null }))
            }) { Text("저장") }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = onClose) { Text("취소") } },
    )
}
