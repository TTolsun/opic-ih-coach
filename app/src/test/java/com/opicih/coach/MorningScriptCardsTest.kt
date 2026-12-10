package com.opicih.coach

import com.opicih.coach.data.db.ChunkEntity
import com.opicih.coach.data.db.ContentSource
import com.opicih.coach.data.db.ScriptEntity
import com.opicih.coach.data.db.ScriptVersion
import com.opicih.coach.data.seed.SeedScripts
import com.opicih.coach.learning.BundledSegments
import com.opicih.coach.learning.Glossary
import com.opicih.coach.learning.MorningRoutineBuilder
import com.opicih.coach.learning.MorningStep
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class MorningScriptCardsTest {
    private val assets = listOf("src/main/assets/seed", "app/src/main/assets/seed").map(::File).first { it.isDirectory }
    private val glossary = Glossary.parse(assets.resolve("glossary.json").readText())
    private val topics = listOf("user_scripts_2026.json", "roleplay_templates.json").flatMap {
        Json.decodeFromString<SeedScripts>(assets.resolve(it).readText()).scripts
    }.associate { it.question to it.topic }
    private val scripts = BundledSegments.parse(assets.resolve("scene_scripts.json").readText()).items.map {
        ScriptEntity(topic = topics[it.question] ?: "Appointments", title = it.title, question = it.question, original = "",
            sceneText = it.answerText(), activeVersion = ScriptVersion.SCENE.name)
    }.sortedBy { it.topic }

    @Test fun adjacentDaysOfferDifferentPhrasesFromTheActiveBundledAnswersEvenWithoutRatings() {
        val pool = MorningRoutineBuilder.pool(scripts, glossary, emptyList())
        assertTrue(pool.all { card -> scripts.any { it.studyText.contains(card.example) } && card.example.contains(card.phrase) })
        assertEquals(pool.size, pool.distinctBy { it.phrase.lowercase() }.size)
        val days = (100L..106L).map { day ->
            val items = MorningRoutineBuilder.build(pool, day)
            assertEquals(items, MorningRoutineBuilder.build(pool.reversed(), day))
            items.filter { it.step == MorningStep.NEW }.map { it.chunk.phrase }.toSet()
        }
        assertTrue(days.all { it.size == 5 })
        assertTrue(days.zipWithNext().all { (a, b) -> a.intersect(b).isEmpty() })
        assertTrue(days.flatten().distinct().size >= 25)
    }

    @Test fun changingOrRemovingAScriptUpdatesTheExampleAndKeepsExistingReviews() {
        val script = scripts.first().copy(original = "I lose track of time at work.", activeVersion = ScriptVersion.ORIGINAL.name)
        val card = MorningRoutineBuilder.pool(listOf(script), glossary, emptyList()).single { it.phrase == "lose track of time" }
            .copy(id = 83, lastResult = "FAIL", dueEpochDay = 200)
        val edited = script.copy(original = "At home I lose track of time.")
        val pool = MorningRoutineBuilder.pool(listOf(edited), glossary, listOf(card))
        val review = MorningRoutineBuilder.build(pool, 200).first()
        assertEquals(MorningStep.WRONG, review.step)
        assertEquals(83L, review.chunk.id)
        assertEquals(edited.original, review.chunk.example)
        assertFalse(MorningRoutineBuilder.build(pool, 199).any { it.chunk.id == card.id })
        assertTrue(MorningRoutineBuilder.pool(emptyList(), glossary, listOf(card)).isEmpty())
        val saved = card.copy(source = ContentSource.SCRIPT_LOOKUP.name)
        assertEquals(listOf(saved), MorningRoutineBuilder.pool(emptyList(), glossary, listOf(saved)))
    }

    @Test fun everyBundledScriptProvidesItsOwnExampleAcrossSevenFiveCardDays() {
        val pool = MorningRoutineBuilder.pool(scripts, glossary, emptyList())
        val expected = scripts.associateBy { "${it.topic} · ${it.title}" }
        assertEquals(33, expected.size)
        assertEquals(expected.keys, pool.map { it.category }.toSet())
        pool.forEach { card -> assertTrue(expected.getValue(card.category).studyText.contains(card.example)) }
        for (start in 0L until 33L) {
            val week = (start until start + 7).flatMap { day ->
                MorningRoutineBuilder.build(pool, day).filter { it.step == MorningStep.NEW }.map { it.chunk.category }
                    .also { assertEquals(5, it.distinct().size) }
            }
            assertEquals(expected.keys, week.toSet())
        }
    }

    @Test fun twoScriptPlacesStillCoverTheCatalogAlongsideScheduledAndSavedCards() {
        val active = MorningRoutineBuilder.pool(scripts, glossary, emptyList())
        val due = (1L..2L).map { ChunkEntity(id = it, phrase = "due $it", meaningKo = "", example = "", category = "", lastResult = "OK") }
        val saved = ChunkEntity(id = 3, phrase = "saved", meaningKo = "", example = "", category = "", source = ContentSource.SCRIPT_LOOKUP.name)
        val seen = mutableSetOf<String>()
        for (day in 100L..116L) {
            val chosen = MorningRoutineBuilder.build(active + due + saved, day).filter { it.step == MorningStep.NEW }.map { it.chunk }
            assertTrue(chosen.containsAll(due + saved))
            seen += chosen.filter { it.source == ContentSource.ACTIVE_SCRIPT.name }.map { it.category }
        }
        assertEquals(33, seen.size)
    }

    @Test fun ratingsFavorUnpracticedScriptsAndKeepFutureReviewsOut() {
        var pool = MorningRoutineBuilder.pool(scripts, glossary, emptyList())
        val seen = mutableSetOf<String>()
        for (day in 100L..110L) {
            val picked = MorningRoutineBuilder.build(pool, day).filter { it.step == MorningStep.NEW }.map { it.chunk }
            assertTrue(picked.all { it.lastResult == "NONE" || it.dueEpochDay <= day })
            seen += picked.map { it.category }
            pool = pool.map { if (it in picked) it.copy(lastResult = "OK", lastReviewedEpochDay = day, dueEpochDay = day + 4) else it }
        }
        assertEquals(33, seen.size)
    }

    @Test fun scheduledReviewsFromOneScriptKeepBothPlaces() {
        val cards = MorningRoutineBuilder.pool(scripts, glossary, emptyList())
        val pair = cards.groupBy { it.category }.values.first { it.size >= 2 }.take(2)
        val due = pair.map { it.copy(lastResult = "OK", dueEpochDay = 99) }
        val items = MorningRoutineBuilder.build((cards - pair.toSet()) + due, 100)
        assertEquals(due.toSet(), items.filter { it.step == MorningStep.NEW }.take(2).map { it.chunk }.toSet())
    }

    @Test fun matchingTitlesHaveSeparateCardsAndTheLeastRecentScriptsComeFirst() {
        val originals = listOf("I lose track of time.", "It has a hot spring.").mapIndexed { index, answer ->
            ScriptEntity(id = index + 1L, topic = "My topic", title = "My answer", question = "Q$index", original = answer)
        }
        val pair = MorningRoutineBuilder.pool(originals, glossary, emptyList())
        assertEquals(2, pair.map { it.category }.distinct().size)
        val fresh = (1..6).map { pair.first().copy(phrase = "expression $it", category = "script $it") }
        // Each rated companion records its script's recency, but is not due again yet.
        val history = fresh.drop(1).mapIndexed { index, card ->
            card.copy(phrase = "reviewed $index", lastResult = "OK", lastReviewedEpochDay = index.toLong(), dueEpochDay = 200)
        }
        val chosen = MorningRoutineBuilder.build(fresh + history, 100).filter { it.step == MorningStep.NEW }
        assertEquals(fresh.take(5).map { it.category }, chosen.map { it.chunk.category })
    }

    @Test fun dueCardsAndUserSavedCardsHaveRoomBesideNewScriptPhrases() {
        val active = MorningRoutineBuilder.pool(scripts, glossary, emptyList())
        val saved = ChunkEntity(id = 91, phrase = "my own phrase", example = "my own phrase", meaningKo = "내 표현",
            category = "", source = ContentSource.SCRIPT_LOOKUP.name)
        val due = saved.copy(id = 92, phrase = "due phrase", lastResult = "OK", dueEpochDay = 90)
        val chosen = MorningRoutineBuilder.build(active + listOf(saved, due), 100).filter { it.step == MorningStep.NEW }
        assertTrue(chosen.any { it.chunk == saved } && chosen.any { it.chunk == due })
        assertEquals(3, chosen.count { it.chunk.source == ContentSource.ACTIVE_SCRIPT.name })
    }
}
