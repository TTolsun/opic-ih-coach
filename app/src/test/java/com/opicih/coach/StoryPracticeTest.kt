package com.opicih.coach

import com.opicih.coach.data.db.QuestionEntity
import com.opicih.coach.data.db.QuestionType
import com.opicih.coach.data.db.ScriptEntity
import com.opicih.coach.learning.StoryPractice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StoryPracticeTest {
    private val past = QuestionType.PAST_EXPERIENCE.name
    private val linked = ScriptEntity(topic = "Travel", title = "Trip", original = "My trip",
        question = "Tell me about your train ride.", questionType = past, storyIds = "S10; U1")

    @Test fun linkedPastQuestionsComeFirstWithoutDuplicatesOrUnrelatedScripts() {
        val bank = QuestionEntity(topic = "Travel", text = "What happened at the airport?", type = past, source = "USER_LIST")
        val prompts = StoryPractice.questions("U1", listOf(
            linked, linked.copy(question = "Tell me about your TRAIN ride!"),
            linked.copy(question = "Wrong story", storyIds = "U10"),
            linked.copy(question = "Wrong type", questionType = QuestionType.ROUTINE.name)),
            listOf(bank, bank.copy(text = "Other type", type = QuestionType.DESCRIPTION.name)))
        assertEquals(linked.question, prompts.first())
        assertEquals(bank.text, prompts.last())
        assertEquals(5, prompts.size)
    }

    @Test fun unlinkedStoriesHaveDistinctPromptsAndQuestionSpecificFeedback() {
        val prompts = StoryPractice.questions("U3", emptyList(), emptyList())
        assertTrue(prompts.distinct().size >= 2)
        val first = "First I went to the station."
        val last = "In the end I took a bus."
        val raw = "$first $last"
        val feedback = StoryPractice.feedback(prompts[0], raw)
        assertEquals(2, feedback.sentences)
        assertTrue(feedback.pastForms > 0)
        assertEquals(0, feedback.tenseErrors)
        assertTrue(feedback.connection.orEmpty().startsWith("First"))
        assertTrue(StoryPractice.feedback(prompts[1], raw).connection.orEmpty().startsWith("In the end"))
        assertNull(StoryPractice.feedback(prompts[1], first).connection)
    }

    @Test fun countsTenseErrorsAndIgnoresEchoesAndUnrelatedSentences() {
        val question = linked.question
        assertNull(StoryPractice.feedback(question, question).connection)
        assertNull(StoryPractice.feedback(question, "Yesterday I went swimming.").connection)
        val answer = StoryPractice.feedback(question, "Yesterday I go to the train station.")
        assertEquals(1, answer.tenseErrors)
        assertTrue(answer.connection.orEmpty().contains("train"))
    }
}
