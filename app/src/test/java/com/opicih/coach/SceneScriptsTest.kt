package com.opicih.coach

import com.opicih.coach.data.backup.BackupManager
import com.opicih.coach.data.db.ContentSource
import com.opicih.coach.data.db.ScriptEntity
import com.opicih.coach.data.db.ScriptVersion
import com.opicih.coach.data.seed.AppointmentSeed
import com.opicih.coach.data.seed.SeedScript
import com.opicih.coach.data.seed.SeedScripts
import com.opicih.coach.data.seed.installScene
import com.opicih.coach.data.seed.newBundledScripts
import com.opicih.coach.learning.BundledSegments
import com.opicih.coach.learning.ListenCycleBuilder
import com.opicih.coach.learning.ListenLang
import com.opicih.coach.learning.ListenPart
import com.opicih.coach.learning.ScriptSegmenter
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class SceneScriptsTest {
    private fun asset(file: String) = listOf("src/main/assets/seed", "app/src/main/assets/seed")
        .map { File(it, file) }.first { it.isFile }.readText()
    private val scenes = BundledSegments.parse(asset("scene_scripts.json")).items
    private val seed = listOf("user_scripts_2026.json", "roleplay_templates.json").flatMap {
        Json.decodeFromString(SeedScripts.serializer(), asset(it)).scripts
    } + Json.decodeFromString<List<AppointmentSeed>>(asset("appointments.json")).map {
        SeedScript("Appointments", it.title, it.type, question = it.question, original = it.original)
    }

    @Test fun allOriginalQuestionsOpenWithTheirOwnPlayableTranslatedAnswer() {
        assertEquals(33, scenes.size)
        assertEquals(seed.map { it.title to it.question }.toSet(), scenes.map { it.title to it.question }.toSet())
        for ((index, item) in seed.withIndex()) {
            val scene = scenes.single { it.question == item.question }
            val original = ScriptEntity(id = index + 1L, topic = item.topic, title = item.title, question = item.question,
                original = item.original, source = if (item.type == "ROLEPLAY") ContentSource.AI_SAMPLE.name else ContentSource.SEED_USER.name,
                storyIds = item.stories, masteryScore = 61, srsStep = 3, dueEpochDay = 21000)
            val script = original.installScene(scene)
            assertEquals(original.original, script.original)
            assertEquals(original.masteryScore, script.masteryScore)
            assertEquals(original.dueEpochDay, script.dueEpochDay)
            assertEquals(ScriptVersion.SCENE, script.active)
            assertEquals(scene.answerText(), script.studyText)
            assertEquals(scene.keywords, script.keywordList())
            assertTrue(script.keywordList().isNotEmpty())
            assertNotNull(item.title, BundledSegments.rowsFor(item.question, script.studyText, scenes))
            val full = ListenCycleBuilder.forScript(script, null).steps.filter { it.part == ListenPart.FULL }
            assertEquals(listOf(ListenLang.KO to script.studyMeaning, ListenLang.EN to script.studyText), full.map { it.lang to it.text })
            with(BackupManager.Companion) { assertEquals(script, script.toBackup().toEntity()) }
        }
    }

    @Test fun installationPreservesImportsAndNeverResetsEditsOrALaterChoice() {
        val scene = scenes.first()
        val imported = ScriptEntity(topic = "Travel", title = scene.title, question = scene.question, original = "My notes.")
        assertSame(imported, imported.installScene(scene))
        val base = imported.copy(source = ContentSource.SEED_USER.name, original = seed.first().original, natural = "My personal version.")
        listOf(base.copy(original = "Personal original."), base.copy(koreanMeaning = "내 번역"),
            base.copy(activeVersion = ScriptVersion.NATURAL.name)).forEach {
            assertSame(it, it.installScene(scene))
        }
        val chosen = base.installScene(scene).copy(activeVersion = ScriptVersion.NATURAL.name)
        assertSame(chosen, chosen.installScene(scene))
        assertEquals("My personal version.", chosen.studyText)
        val edited = chosen.copy(sceneText = "My edited answer.", activeVersion = ScriptVersion.SCENE.name)
        assertSame(edited, edited.installScene(scene))
        assertEquals("My edited answer.", edited.studyText)
    }

    @Test fun osakaScenesAndRepeatedStomachachesKeepTheirOwnOutcomes() {
        fun answer(topic: String, title: String) = scenes.single {
            it.question == seed.single { s -> s.topic == topic && s.title == title }.question
        }.answerText().lowercase()
        val trip = answer("Overseas Travel", "Recent Trip")
        val meal = answer("Overseas Travel", "Memorable Experience")
        val vacation = answer("Vacation", "Memorable Vacation")
        assertTrue("hot spring" in trip && "stomachache" !in trip)
        assertTrue("takoyaki" in meal && "hot spring" !in meal)
        assertTrue("hot spring" in vacation && "drugstore" in vacation)
        assertTrue("friend's house" in answer("Domestic Travel", "Travel Experience"))
        assertTrue("final shot" in answer("Movies", "Memorable Experience"))
    }

    @Test fun knownShippedSceneRefreshesOnceAndPreservesPersonalVersionsAndEdits() {
        val item = scenes.first()
        val old = ScriptEntity(topic = "Travel", title = item.title, question = item.question,
            source = ContentSource.SEED_USER.name, original = "Original.", sceneText = "Previous.",
            sceneMeaning = "이전 번역", sceneKeywords = "old", natural = "My answer.",
            activeVersion = ScriptVersion.NATURAL.name, masteryScore = 58, dueEpochDay = 21001)
        val update = item.copy(previousSignatures = listOf("earlier release", ScriptSegmenter.sourceHash(item.question, "Previous.\u0000이전 번역\u0000old")))
        val refreshed = old.installScene(update)
        assertEquals(item.answerText(), refreshed.sceneText)
        assertEquals("My answer.", refreshed.studyText)
        assertEquals(old.masteryScore, refreshed.masteryScore)
        assertEquals(old.dueEpochDay, refreshed.dueEpochDay)
        assertSame(refreshed, refreshed.installScene(update))
        listOf(old.copy(sceneText = "Edited."), old.copy(sceneMeaning = "내 번역"), old.copy(sceneKeywords = "mine")).forEach {
            assertSame(it, it.installScene(update))
        }
    }

    @Test fun importedAppointmentRefreshesOnlyItsPreviouslyAdoptedBundledScene() {
        val item = scenes.single { it.title == "Routine Health Checkup - IH" }
        val imported = ScriptEntity(id = 42, topic = "Appointments", title = item.title, question = item.question,
            original = "My own original.", source = ContentSource.USER_IMPORT.name, masteryScore = 75)
        assertSame(imported, imported.installScene(item))
        val previous = imported.copy(
            sceneText = "I go to the clinic at work for my annual checkup. At my last checkup, they ran the usual tests and measured my height. Everything came back normal, which was a relief. What surprised me was my height. I was 186 centimeters tall. Now I'm curious what the number will be next year.",
            sceneMeaning = "저는 매년 건강검진을 받으러 사내 의원에 가요. 지난 검진에서는 평소처럼 검사를 받고 키도 쟀어요. 검사 결과가 모두 정상이라 안심했어요. 놀라웠던 건 제 키였어요. 186센티미터가 나왔거든요. 내년엔 몇 센티미터가 나올지 궁금해요.",
            sceneKeywords = "clinic at work\nusual tests\nnormal results\n186 centimeters",
            activeVersion = ScriptVersion.SCENE.name,
        )
        val refreshed = previous.installScene(item)
        assertEquals(item.answerText(), refreshed.studyText)
        assertEquals(imported.original, refreshed.original)
        assertEquals(imported.source, refreshed.source)
        assertEquals(imported.masteryScore, refreshed.masteryScore)
        assertSame(refreshed, refreshed.installScene(item))
        val switched = previous.copy(activeVersion = ScriptVersion.ORIGINAL.name).installScene(item)
        assertEquals(imported.original, switched.studyText)
        assertEquals(item.answerText(), switched.sceneText)
        val edited = previous.copy(sceneMeaning = "내가 쓴 번역")
        assertSame(edited, edited.installScene(item))
    }

    @Test fun bankAndMovieAdditionsInstallOnceAndShareTheApprovedPassages() {
        val scripts = Json.decodeFromString(SeedScripts.serializer(), asset("user_scripts_2026.json")).scripts
        val additions = newBundledScripts(scripts, 1, emptyList())
        assertEquals(setOf("Bank Description", "Banks Then and Now", "Movie Theater Description"), additions.map { it.title }.toSet())
        assertEquals(scripts, newBundledScripts(scripts, 0, emptyList()))
        assertTrue(newBundledScripts(scripts, 2, emptyList()).isEmpty())
        val existing = additions.map { ScriptEntity(topic = it.topic, title = it.title, question = it.question, original = "My edit.", source = ContentSource.SEED_USER.name) }
        assertTrue(newBundledScripts(scripts, 1, existing).isEmpty())
        assertEquals(additions.drop(1), newBundledScripts(scripts, 0, existing.take(1)))
        val imported = existing.map { it.copy(source = ContentSource.USER_IMPORT.name) }
        val oldBackup = BackupManager.decode("""{"version":12}""")
        assertEquals(additions, newBundledScripts(scripts, oldBackup.seedVersion, imported))
        val currentBackup = BackupManager.decode(BackupManager.encode(oldBackup.copy(seedVersion = 2)))
        assertTrue(newBundledScripts(scripts, currentBackup.seedVersion, imported).isEmpty())
        fun uses(name: String) = scenes.filter { item -> item.parts.any { it.scene == name } }.map { it.title }.toSet()
        assertEquals(setOf("Bank Description", "Banks Then and Now"), uses("사내 은행 앱 예약"))
        assertEquals(setOf("Movie Theater Description", "Movie Routine"), uses("메가박스 리클라이너 좌석"))
    }

    @Test fun everySharedSceneIsUsedIntactByMultipleQuestions() {
        val file = BundledSegments.parse(asset("scene_scripts.json"))
        val uses = scenes.flatMap { item -> item.parts.mapNotNull { part -> part.scene?.let { it to item } } }
        for ((name, sentences) in file.sharedScenes) {
            val questions = uses.filter { it.first == name }.map { it.second }.distinct()
            assertTrue(name, questions.size >= 2)
            assertTrue(name, sentences.isNotEmpty() && sentences.all { it.en.isNotBlank() && it.ko.isNotBlank() })
            questions.forEach { item -> assertEquals(sentences, item.parts.single { it.scene == name }.sentences) }
        }
    }
}
