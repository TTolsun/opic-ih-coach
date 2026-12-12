package com.opicih.coach.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.opicih.coach.data.db.StoryEntity
import com.opicih.coach.learning.StoryMap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.opicih.coach.data.db.ContentSource
import com.opicih.coach.data.db.PracticeMode
import com.opicih.coach.data.db.QuestionType
import com.opicih.coach.data.db.RevisionOrigin
import com.opicih.coach.data.db.RevisionStatus
import com.opicih.coach.data.db.ScriptEntity
import com.opicih.coach.data.db.ScriptVersion
import com.opicih.coach.data.prefs.Settings
import com.opicih.coach.learning.GradeTargets
import com.opicih.coach.importer.ImportService
import com.opicih.coach.importer.ImportException
import com.opicih.coach.importer.ImportResult
import com.opicih.coach.importer.QuestionClassifier
import com.opicih.coach.ui.LocalContainer
import com.opicih.coach.ui.components.Banner
import com.opicih.coach.ui.components.GlossaryText
import com.opicih.coach.ui.components.LookedUpList
import com.opicih.coach.ui.components.Pill
import com.opicih.coach.ui.components.SectionCard
import com.opicih.coach.ui.components.SourceTag
import com.opicih.coach.ui.theme.EnglishReading
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.time.LocalDate

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ScriptsScreen(
    onOpen: (Long) -> Unit,
    onNew: () -> Unit,
    onImport: () -> Unit,
    onFrames: () -> Unit,
    onListen: () -> Unit,
    onSceneDrill: (String) -> Unit,
    onStoryBank: () -> Unit,
    pendingOnly: Boolean = false,
) {
    val c = LocalContainer.current
    // null = 아직 로딩 전. 빈 목록으로 먼저 그리면 복원된 스크롤 위치가 0으로 초기화된다.
    val loadedScripts by c.dao.scriptsFlow().collectAsState(initial = null)
    val pending by c.dao.pendingRevisionsFlow().collectAsState(initial = null)
    var query by rememberSaveable { mutableStateOf("") }
    val scripts = loadedScripts ?: return
    if (pendingOnly && pending == null) return
    val pendingIds = pending.orEmpty().map { it.scriptId }.toSet()
    val listed = if (pendingOnly) scripts.filter { it.id in pendingIds } else scripts
    var byScene by rememberSaveable { mutableStateOf(true) }
    val sceneNames = remember(listed) {
        listed.associate { script -> script.id to c.seed.studyParts(script).mapNotNull { it.scene }.distinct() }
    }
    val hasScenes = !pendingOnly && sceneNames.values.any { it.isNotEmpty() }
    val showScenes = byScene && hasScenes && query.isBlank()
    val filtered = remember(listed, query, sceneNames) {
        listed.filter { it.matchesSearch(query) || sceneNames.getValue(it.id).any { name -> name.contains(query.trim(), ignoreCase = true) } }
    }
    val groups = remember(filtered, showScenes, sceneNames) {
        if (showScenes) buildMap<String, MutableList<ScriptEntity>> {
            for (script in filtered) {
                for (name in sceneNames.getValue(script.id)) getOrPut(name) { mutableListOf() }.add(script)
            }
            val independent = filtered.filter { sceneNames.getValue(it.id).isEmpty() }
            if (independent.isNotEmpty()) put("개별 대본", independent.toMutableList())
        } else filtered.groupBy { it.topic }
    }

    Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item {
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(query, { query = it }, leadingIcon = { Icon(Icons.Filled.Search, null) }, placeholder = { Text("검색") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                if (!pendingOnly) {
                    Spacer(Modifier.height(8.dp))
                    var showTools by rememberSaveable { mutableStateOf(false) }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledTonalButton(onClick = onStoryBank) { Text("스토리 뱅크") }
                        TextButton(onClick = { showTools = !showTools }) { Text(if (showTools) "스크립트 관리 접기" else "스크립트 관리") }
                    }
                    if (showTools) FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledTonalButton(onClick = onImport, contentPadding = PaddingValues(horizontal = 12.dp)) { Icon(Icons.Filled.FileOpen, null); Spacer(Modifier.width(4.dp)); Text("가져오기") }
                        OutlinedButton(onClick = onNew, contentPadding = PaddingValues(horizontal = 12.dp)) { Icon(Icons.Filled.Edit, null); Spacer(Modifier.width(4.dp)); Text("직접 작성") }
                        OutlinedButton(onClick = onFrames, contentPadding = PaddingValues(horizontal = 12.dp)) { Text("문장 틀") }
                    }
                    if (scripts.isNotEmpty()) {
                        Spacer(Modifier.height(8.dp))
                        FilledTonalButton(onClick = onListen, modifier = Modifier.fillMaxWidth()) { Icon(Icons.Filled.Headphones, null); Spacer(Modifier.width(6.dp)); Text("소리로 듣기 (하루 종일 재생)") }
                    }
                }
                if (filtered.isEmpty()) {
                    Spacer(Modifier.height(16.dp))
                    val emptyMessage = when {
                        pendingOnly && listed.isEmpty() -> "승인을 기다리는 개선안이 없습니다."
                        listed.isEmpty() -> "스크립트가 없습니다."
                        else -> "검색 결과가 없습니다."
                    }
                    Text(emptyMessage, style = MaterialTheme.typography.bodyMedium)
                }
                if (hasScenes) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Pill("장면별", byScene) { byScene = true }
                    Pill("주제별", !byScene) { byScene = false }
                }
            }
            groups.forEach { (topic, list) ->
                if (showScenes) {
                    item(key = "scene_$topic") {
                        SectionCard(title = "$topic · 질문 ${list.size}개", collapsible = true, initiallyExpanded = false,
                            trailing = {
                                if (c.seed.sceneDrill(topic) != null) TextButton(onClick = { onSceneDrill(topic) }) {
                                    Text("질문 연습")
                                }
                            }) {
                            val shared = remember(list.first(), topic) { c.seed.studyParts(list.first()).find { it.scene == topic } }
                            shared?.let { part ->
                                Text(part.sentences.joinToString(" ") { it.en }, style = EnglishReading)
                                Text(part.sentences.joinToString(" ") { it.ko }, style = MaterialTheme.typography.bodyMedium)
                            }
                            list.forEach { script ->
                                HorizontalDivider(Modifier.padding(vertical = 4.dp))
                                Column(Modifier.fillMaxWidth().clickable { onOpen(script.id) }.padding(vertical = 8.dp)) {
                                    Text("${script.topic} · ${script.title}", style = MaterialTheme.typography.labelMedium)
                                    Text(script.question, style = MaterialTheme.typography.bodyMedium)
                                }
                            }
                        }
                    }
                    return@forEach
                }
                item(key = "h_$topic") {
                    Text(topic, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 12.dp, bottom = 4.dp))
                }
                items(list, key = { "script_${topic}_${it.id}" }) { s ->
                    SectionCard(Modifier.clickable { onOpen(s.id) }) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(s.title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                            // Muted: when most scripts have a proposal waiting, a primary-colored badge on every card was noise.
                            if (s.id in pendingIds) SourceTag("개선안 대기")
                        }
                        Text(s.question, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2)
                        Spacer(Modifier.height(6.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            SourceTag(s.mastery.label)
                            if (s.active != ScriptVersion.ORIGINAL) SourceTag("학습본: ${s.active.label}")
                            if (s.linkedGroupId != null) SourceTag("유사 문항 연결")
                        }
                    }
                }
            }
            item { Spacer(Modifier.height(24.dp)) }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ScriptDetailScreen(id: Long, onPractice: (Long, PracticeMode) -> Unit, onQuestion: (Long, String) -> Unit, onEdit: (Long) -> Unit, onDeleted: () -> Unit) {
    val c = LocalContainer.current
    val scope = rememberCoroutineScope()
    val script by c.dao.scriptFlow(id).collectAsState(initial = null)
    val revisions by c.dao.revisionsFlow(id).collectAsState(initial = emptyList())
    val settings by c.settings.flow.collectAsState(initial = Settings())
    // 비교할 버전을 고른 상태는 화면 회전 후에도 유지한다.
    var pickedTab by rememberSaveable { mutableStateOf<ScriptVersion?>(null) }
    var busy by remember { mutableStateOf(false) }
    var message by rememberSaveable { mutableStateOf<String?>(null) }
    var confirmDelete by rememberSaveable { mutableStateOf(false) }
    val s = script ?: run { Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }; return }
    val stories by remember { c.dao.storiesFlow() }.collectAsState(initial = null)
    val library = stories ?: return
    val alternatives = s.comparisonVersions()
    val tab = pickedTab?.takeIf { it in alternatives } ?: alternatives.firstOrNull()

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Column {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                SourceTag(ContentSource.of(s.source).label)
                SourceTag(s.type.label)
                SourceTag("${s.mastery.label} · ${s.masteryScore}")
            }
            Spacer(Modifier.height(8.dp))
            Text("${s.topic} · ${s.title}", style = MaterialTheme.typography.titleLarge)
            // The question is a caption here, not reading material, so it uses a tighter line height than EnglishReading.
            Text(s.question, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            SectionCard(title = "외울 대본") {
                StudyPassage(s)
                Row {
                    TextButton(onClick = { c.tts.speak(s.studyText) }) { Text("대본 듣기") }
                    FilledTonalButton(onClick = { onPractice(s.id, PracticeMode.READ_LISTEN) }) { Text("이 대본 외우기") }
                }
            }
            StoryReuseQuestions(s) { onQuestion(s.id, it) }
            Spacer(Modifier.height(6.dp))
            val dueIn = s.dueEpochDay - LocalDate.now().toEpochDay()
            Text(if (dueIn <= 0) "오늘 복습" else "${dueIn}일 뒤 복습 · 예상 발화 ${s.estSeconds}초", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (s.sceneText == null) {
                // Which real story this answer tells, and where else that story is used (C: 이야기 묶음).
                val allScripts by c.dao.scriptsFlow().collectAsState(initial = emptyList())
                val personalScripts = remember(allScripts) { allScripts.filter { it.source != ContentSource.AI_SAMPLE.name } }
                StoryMap.siblings(s, library, personalScripts).forEach { (story, others) ->
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "이야기: ${story.titleKo}" + if (others.isEmpty()) "" else " · 다른 답변 ${others.size}개에서도 사용 (${others.map { it.topic }.distinct().joinToString()})",
                        style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary,
                    )
                }
                // The learner links (or unlinks) stories here, including scripts they imported themselves.
                var pickStory by remember { mutableStateOf(false) }
                TextButton(onClick = { pickStory = true }) {
                    Text(if (StoryMap.storyIdsOf(s).isEmpty()) "이야기 연결하기" else "이야기 바꾸기")
                }
                if (pickStory) StoryPickerDialog(
                    library, StoryMap.storyIdsOf(s), onDismiss = { pickStory = false },
                    onCreate = c.scripts::saveStory,
                ) { ids ->
                    pickStory = false
                    // "" (not null) marks "no story" chosen on purpose, so bundled links are not filled in again.
                    scope.launch { c.dao.updateScript(s.copy(storyIds = ids.joinToString(","), updatedAt = System.currentTimeMillis())) }
                }
            }
        }

        if (tab != null) SectionCard(title = "다른 버전 보기", collapsible = true, initiallyExpanded = false) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                alternatives.forEach { v -> Pill(v.label, tab == v) { pickedTab = v } }
            }
            Spacer(Modifier.height(10.dp))
            val text = s.textForVersion(tab).orEmpty()
            if (tab == ScriptVersion.KEYWORDS) Text(text, style = EnglishReading)
            else StudyPassage(s.copy(activeVersion = tab.name))
            if (tab == ScriptVersion.IH_TARGET) {
                val words = text.trim().split(Regex("\\s+")).count { it.isNotEmpty() }
                Text(GradeTargets.fitLabel(words, settings.targetGrade), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { c.tts.speak(text, 0.95f) }) { Icon(Icons.AutoMirrored.Filled.VolumeUp, "듣기") }
                TextButton(onClick = { c.tts.speak(text, 0.75f) }) { Text("0.75x") }
                Spacer(Modifier.weight(1f))
                if (tab != ScriptVersion.KEYWORDS && s.active != tab) TextButton(onClick = { scope.launch { c.scripts.setActive(s, tab) } }) { Text("이 버전으로 학습") }
            }
        }

        LookedUpList(s.id)

        // Pending improvements: original vs proposal, with Korean reasons, approve/reject
        val pending = revisions.filter { it.status == RevisionStatus.PENDING.name }
        if (pending.isNotEmpty()) {
            Text("승인 대기 개선안", style = MaterialTheme.typography.titleMedium)
            // The original used to be printed in full inside every proposal card; it is one tab away in 버전.
            Text("제안 내용을 확인하고 학습에 사용할 버전을 선택하세요.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            pending.forEach { r ->
                SectionCard(title = ScriptVersion.of(r.version).label, trailing = { SourceTag(RevisionOrigin.entries.firstOrNull { it.name == r.origin }?.label ?: r.origin) }) {
                    if (r.version == ScriptVersion.KEYWORDS.name) Text(r.text, style = MaterialTheme.typography.bodyMedium)
                    else GlossaryText(r.text, s.id, style = MaterialTheme.typography.bodyMedium)
                    val rv = ScriptVersion.of(r.version)
                    Spacer(Modifier.height(6.dp))
                    // Length against the original, so a proposal that shortens the answer is visible before approving.
                    if (rv == ScriptVersion.IH_TARGET || rv == ScriptVersion.NATURAL) {
                        val words = { t: String -> t.trim().split(Regex("\\s+")).count { it.isNotEmpty() } }
                        Text("원문 ${words(s.original)}단어 → 개선안 ${GradeTargets.fitLabel(words(r.text), settings.targetGrade)}",
                            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Text(
                        if (rv.becomesStudyTextOnApprove) "승인하면 이 버전이 학습본이 됩니다. 원문은 그대로 남습니다."
                        else "승인해도 학습본은 바뀌지 않습니다.",
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (r.reasonKo.isNotBlank()) {
                        Spacer(Modifier.height(8.dp))
                        Text("변경 이유", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                        Text(r.reasonKo, style = MaterialTheme.typography.bodySmall)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { scope.launch { c.scripts.approve(r); pickedTab = ScriptVersion.of(r.version) } }) { Text("승인") }
                        OutlinedButton(onClick = { scope.launch { c.scripts.reject(r) } }) { Text("거절") }
                        IconButton(onClick = { c.tts.speak(r.text, 0.95f) }) { Icon(Icons.AutoMirrored.Filled.VolumeUp, "듣기") }
                    }
                }
            }
        }

        SectionCard(title = "AI 개선") {
            val ai = c.realAi(settings)
            Text(
                if (ai != null) "${ai.engineName} · 결과는 승인 대기로 저장됩니다. API 비용이 발생합니다."
                else "AI가 꺼져 있어 Short/Keywords만 만들 수 있습니다. 전체 개선은 설정에서 AI를 켜야 합니다.",
                style = MaterialTheme.typography.bodySmall,
            )
            Spacer(Modifier.height(8.dp))
            Button(enabled = !busy, onClick = {
                busy = true; message = null
                scope.launch {
                    val stories = c.dao.stories().joinToString("; ") { "${it.id} ${it.titleKo}: ${it.summary}" }
                    val shared = c.seed.studyParts(s).filter { it.scene != null }.flatMap { part -> part.sentences.map { it.en } }
                    c.scripts.requestImprovement(s, c.coach(settings), stories, c.glossary, shared)
                        .onSuccess { r ->
                            message = "개선안 ${r.revisions}개를 승인 대기로 저장했습니다." +
                                if (r.glossary > 0) " 새 표현 뜻 ${r.glossary}개를 추가했습니다." else ""
                        }
                        .onFailure { e -> message = e.message }
                    busy = false
                }
            }) {
                if (busy) CircularProgressIndicator(Modifier.height(18.dp).width(18.dp), strokeWidth = 2.dp) else Icon(Icons.Filled.AutoAwesome, null)
                Spacer(Modifier.width(6.dp)); Text(if (ai != null) "AI 개선 요청" else "로컬 Short/Keywords 만들기")
            }
            message?.let { Spacer(Modifier.height(6.dp)); Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { onEdit(s.id) }) { Icon(Icons.Filled.Edit, null); Spacer(Modifier.width(6.dp)); Text("편집") }
            OutlinedButton(onClick = { confirmDelete = true }, colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)) {
                Icon(Icons.Filled.Delete, null); Spacer(Modifier.width(6.dp)); Text("삭제")
            }
        }
        Spacer(Modifier.height(24.dp))
    }

    if (confirmDelete) AlertDialog(
        onDismissRequest = { confirmDelete = false },
        title = { Text("스크립트 삭제") },
        text = { Text("${s.title}\n개선안도 함께 삭제되며 되돌릴 수 없습니다. 연습 기록은 남습니다.") },
        confirmButton = { TextButton(onClick = { confirmDelete = false; scope.launch { c.scripts.delete(s); onDeleted() } }) { Text("삭제", color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("취소") } },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScriptEditScreen(id: Long, onDone: (Long) -> Unit) {
    val c = LocalContainer.current
    val scope = rememberCoroutineScope()
    var loaded by remember { mutableStateOf<ScriptEntity?>(null) }
    var topic by rememberSaveable { mutableStateOf("") }
    var title by rememberSaveable { mutableStateOf("") }
    var question by rememberSaveable { mutableStateOf("") }
    var original by rememberSaveable { mutableStateOf("") }
    var korean by rememberSaveable { mutableStateOf("") }
    var type by rememberSaveable { mutableStateOf(QuestionType.DESCRIPTION) }
    var typeOpen by remember { mutableStateOf(false) }
    // 복원된 입력값을 DB 값으로 덮어쓰지 않도록, 처음 한 번만 채운다.
    var filled by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(id) {
        if (id > 0) c.dao.script(id)?.let { s ->
            loaded = s
            if (!filled) { topic = s.topic; title = s.title; question = s.question; original = s.studyText; korean = s.studyMeaning.orEmpty(); type = s.type }
        }
        filled = true
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (loaded != null && loaded!!.active != ScriptVersion.ORIGINAL) {
            Banner("학습본(${loaded!!.active.label}) 편집 · 원본은 보존됩니다")
        }
        OutlinedTextField(topic, { topic = it }, label = { Text("주제 (예: Movies)") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
        OutlinedTextField(title, { title = it }, label = { Text("제목") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
        OutlinedTextField(question, { question = it; if (loaded == null) type = QuestionClassifier.infer(it) }, label = { Text("질문 (영어)") }, modifier = Modifier.fillMaxWidth(), minLines = 2)
        ExposedDropdownMenuBox(expanded = typeOpen, onExpandedChange = { typeOpen = it }) {
            OutlinedTextField(type.label, {}, readOnly = true, label = { Text("질문 유형") },
                trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(typeOpen) },
                modifier = Modifier.menuAnchor(MenuAnchorType.PrimaryNotEditable).fillMaxWidth())
            androidx.compose.material3.DropdownMenu(expanded = typeOpen, onDismissRequest = { typeOpen = false }) {
                QuestionType.entries.forEach { t -> DropdownMenuItem(text = { Text(t.label) }, onClick = { type = t; typeOpen = false }) }
            }
        }
        OutlinedTextField(original, { original = it }, label = { Text("영어 답변") }, modifier = Modifier.fillMaxWidth(), minLines = 8)
        OutlinedTextField(korean, { korean = it }, label = { Text("한국어 의미 (선택)") }, modifier = Modifier.fillMaxWidth(), minLines = 2)
        Button(enabled = original.isNotBlank() && question.isNotBlank(), onClick = {
            scope.launch {
                val base = loaded
                val saved = if (base == null) {
                    c.scripts.save(ScriptEntity(topic = topic.ifBlank { "My Scripts" }, title = title.ifBlank { question.take(40) }, question = question, questionType = type.name,
                        original = original, koreanMeaning = korean.ifBlank { null }, source = ContentSource.USER_IMPORT.name, dueEpochDay = LocalDate.now().toEpochDay()))
                } else {
                    val edited = when (base.active) {
                        ScriptVersion.ORIGINAL, ScriptVersion.KEYWORDS -> base.copy(original = original)
                        ScriptVersion.SCENE -> base.copy(sceneText = original, sceneMeaning = korean.ifBlank { null },
                            sceneKeywords = base.sceneKeywords.takeIf { original == base.sceneText })
                        ScriptVersion.NATURAL -> base.copy(natural = original)
                        ScriptVersion.IH_TARGET -> base.copy(ihTarget = original)
                        ScriptVersion.SHORT -> base.copy(shortVersion = original)
                    }
                    c.scripts.save(edited.copy(topic = topic, title = title, question = question, questionType = type.name,
                        koreanMeaning = if (base.active == ScriptVersion.SCENE) base.koreanMeaning else korean.ifBlank { null }))
                }
                c.scripts.relink()
                onDone(saved)
            }
        }, modifier = Modifier.fillMaxWidth()) { Text("저장") }
    }
}

@Composable
fun ImportScreen(onDone: () -> Unit) {
    val c = LocalContainer.current
    val scope = rememberCoroutineScope()
    var raw by rememberSaveable { mutableStateOf("") }
    var fileName by rememberSaveable { mutableStateOf("붙여넣기") }
    var mime by rememberSaveable { mutableStateOf("text/plain") }
    var preview by remember { mutableStateOf<ImportResult?>(null) }
    var needsReanalysis by rememberSaveable { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    fun runImportAction(failureMessage: String, action: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (e: ImportException) {
                error = e.message ?: failureMessage
            } catch (_: Exception) {
                error = failureMessage
            } finally {
                busy = false
            }
        }
    }

    fun showPreview(result: ImportResult) {
        needsReanalysis = false
        preview = result.takeIf { it.scripts.isNotEmpty() }
        if (preview == null) error = "인식된 스크립트가 없습니다."
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        runImportAction("파일을 읽지 못했습니다.") {
            val result = c.importer.readUri(uri)
            raw = result.rawText
            fileName = result.fileName
            mime = result.mime
            showPreview(result)
        }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("TXT · MD · PDF · DOCX", style = MaterialTheme.typography.bodySmall)
        Button(onClick = { picker.launch(ImportService.MIME_TYPES) }, enabled = !busy) { Icon(Icons.Filled.FileOpen, null); Spacer(Modifier.width(6.dp)); Text("파일 선택") }
        OutlinedTextField(
            value = raw,
            onValueChange = { edited ->
                if (!busy && edited != raw) {
                    needsReanalysis = needsReanalysis || preview != null
                    preview = null
                    raw = edited
                    fileName = "붙여넣기"
                    mime = "text/plain"
                    error = null
                }
            },
            enabled = !busy,
            label = { Text("또는 여기에 붙여넣기") },
            minLines = 8,
            maxLines = 14,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedButton(enabled = raw.isNotBlank() && !busy, onClick = {
            runImportAction("스크립트를 분석하지 못했습니다.") {
                showPreview(ImportResult(fileName, mime, raw, c.importer.parseText(raw, fileName)))
            }
        }) { Text("분석하기") }
        if (busy) CircularProgressIndicator()
        error?.let { Banner(it, tone = MaterialTheme.colorScheme.error) }
        if (needsReanalysis && raw.isNotBlank() && !busy && error == null) {
            Text("수정한 내용을 다시 분석하세요.", style = MaterialTheme.typography.bodySmall)
        }
        preview?.let { result ->
            val parsed = result.scripts
            SectionCard(title = "인식된 스크립트 ${parsed.size}개") {
                parsed.take(40).forEach { p ->
                    Text("${p.topic} · ${p.title}", style = MaterialTheme.typography.titleSmall)
                    Text("${p.questionType.label} · 약 ${p.estSeconds}초 · ${p.answer.take(70)}…", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(6.dp))
                }
                if (parsed.size > 40) Text("외 ${parsed.size - 40}개")
            }
            Button(enabled = !busy, onClick = {
                if (preview == result) runImportAction("스크립트를 저장하지 못했습니다.") {
                    c.scripts.importParsed(result.fileName, result.mime, result.rawText, parsed)
                    onDone()
                }
            }, modifier = Modifier.fillMaxWidth()) { Icon(Icons.Filled.Add, null); Spacer(Modifier.width(6.dp)); Text("${parsed.size}개 가져오기") }
        }
    }
}

/**
 * Pick the stories an answer tells. Several can be chosen; none is allowed. A new story can be written here too;
 * it is stored on the device only (id "U…", tags "user") and included in backups.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StoryPickerDialog(
    stories: List<com.opicih.coach.data.db.StoryEntity>,
    current: List<String>,
    onDismiss: () -> Unit,
    onCreate: suspend (com.opicih.coach.data.db.StoryEntity) -> Unit,
    onSave: (List<String>) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var list by remember { mutableStateOf(stories) }
    var picked by remember { mutableStateOf(current.toSet()) }
    var newTitle by remember { mutableStateOf("") }
    var newSummary by remember { mutableStateOf("") }
    var newTopics by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("이 답변의 이야기") },
        text = {
            // Scrolls: with nine stories and the keyboard open, the form and buttons did not fit on a phone screen.
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("이 답변에서 말하는 실제 이야기를 고르세요. 묘사나 습관 답변도 예로 붙일 이야기가 있으면 고릅니다.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    list.forEach { st -> Pill(st.titleKo, st.id in picked) { picked = if (st.id in picked) picked - st.id else picked + st.id } }
                }
                HorizontalDivider(Modifier.padding(vertical = 4.dp))
                Text("새 이야기 만들기", style = MaterialTheme.typography.labelLarge)
                OutlinedTextField(newTitle, { newTitle = it }, label = { Text("이야기 이름 (예: 어릴 적 치과)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(newSummary, { newSummary = it }, label = { Text("장면 요약 (무슨 일이 있었는지)") }, minLines = 2, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(newTopics, { newTopics = it }, label = { Text("쓸 수 있는 주제 (예: 병원, 어린 시절)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                TextButton(enabled = newTitle.isNotBlank(), onClick = {
                    val story = com.opicih.coach.data.db.StoryEntity(
                        id = "U${System.currentTimeMillis()}", titleKo = newTitle.trim(), summary = newSummary.trim(),
                        tags = "user", reusableFor = newTopics.trim(),
                    )
                    scope.launch {
                        onCreate(story)
                        list = list + story
                        picked = picked + story.id
                        newTitle = ""; newSummary = ""; newTopics = ""
                    }
                }) { Text("만들고 선택") }
            }
        },
        confirmButton = { TextButton(onClick = { onSave(list.map { it.id }.filter { it in picked }) }) { Text("저장") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("취소") } },
    )
}
