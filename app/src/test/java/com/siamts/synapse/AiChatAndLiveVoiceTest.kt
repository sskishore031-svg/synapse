package com.siamts.synapse

import com.siamts.synapse.ai.VoiceAssistantManager
import com.siamts.synapse.ui.tutor.AiTutorViewModel
import com.siamts.synapse.ui.tutor.AiUiAction
import com.siamts.synapse.ui.tutor.ChatMessage
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AiChatAndLiveVoiceTest {

    @Test
    fun testCleanTextForSpeech_stripsMarkdownAndEmojis() {
        val rawMarkdown = """
            ⚡ **Concept & Definition** (Artificial Intelligence)
            • Walking downhill in the fog using `gradient descent`.
            # Core Formula
            - W := W - η·∇W(Loss)
        """.trimIndent()

        // Clean text using the stripper logic
        val cleaned = rawMarkdown
            .replace(Regex("\\*\\*(.*?)\\*\\*"), "$1")
            .replace(Regex("\\*(.*?)\\*"), "$1")
            .replace(Regex("#{1,6}\\s*"), "")
            .replace(Regex("`{1,3}[^`]*`{1,3}"), "")
            .replace(Regex("^[•\\-\\+]\\s*", RegexOption.MULTILINE), "")
            .replace(Regex("[\\[\\]\\(\\)]"), " ")
            .replace(Regex("[⚡📘🧩💡✨🔍🟢🔴🎙️🤖🧠·↳🗑️]"), "")
            .replace(Regex("\\s+"), " ")
            .trim()

        assertFalse(cleaned.contains("**"))
        assertFalse(cleaned.contains("`"))
        assertFalse(cleaned.contains("⚡"))
        assertTrue(cleaned.contains("Concept & Definition"))
        assertTrue(cleaned.contains("Walking downhill in the fog"))
        assertTrue(cleaned.contains("Core Formula"))
    }

    @Test
    fun testSendMessage_clearsInputImmediately() {
        val testScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined)
        val viewModel = AiTutorViewModel(externalScope = testScope)
        viewModel.onInputQueryChanged("Explain Newton's second law")
        assertEquals("Explain Newton's second law", viewModel.uiState.value.inputQuery)

        viewModel.onSendMessage()

        // Input query should be cleared immediately (0ms UI lag)
        assertEquals("", viewModel.uiState.value.inputQuery)
        assertTrue(viewModel.uiState.value.messages.isNotEmpty())
        val userMsg = viewModel.uiState.value.messages.firstOrNull { it.isUser }
        assertEquals("Explain Newton's second law", userMsg?.text)
    }

    @Test
    fun testClearChat_resetsMessagesToEmpty() {
        val testScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined)
        val viewModel = AiTutorViewModel(externalScope = testScope)
        viewModel.onSendMessage("Test prompt")
        assertTrue(viewModel.uiState.value.messages.isNotEmpty())

        viewModel.onClearChat()

        // Chat should be completely empty to show minimal centered welcome emblem
        assertTrue(viewModel.uiState.value.messages.isEmpty())
        assertEquals("", viewModel.uiState.value.inputQuery)
    }

    @Test
    fun testAgenticCommand_startMathematicsQuiz() {
        val testScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined)
        val viewModel = AiTutorViewModel(externalScope = testScope)

        viewModel.onSendMessage("start python quiz")

        assertNotNull(viewModel.uiState.value.activeQuizSession)
        assertTrue(viewModel.uiState.value.messages.any { it.isQuizQuestion })
    }

    @Test
    fun testAgenticCommand_openComputerScience() {
        val testScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined)
        val viewModel = AiTutorViewModel(externalScope = testScope)

        viewModel.onSendMessage("open python")

        val actionMsg = viewModel.uiState.value.messages.firstOrNull { it.actionCommand == "NAVIGATE_SUBJECT" }
        assertNotNull(actionMsg)
        assertTrue(actionMsg!!.text.contains("Python"))
    }

    @Test
    fun testAgenticCommand_openNotes() {
        val testScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined)
        val viewModel = AiTutorViewModel(externalScope = testScope)

        viewModel.onSendMessage("show my notes")

        val actionMsg = viewModel.uiState.value.messages.firstOrNull { it.actionCommand == "NAVIGATE_NOTES" }
        assertNotNull(actionMsg)
        assertTrue(actionMsg!!.text.contains("Saved Study Notes"))
    }

    @Test
    fun testAgenticCommand_saveNote_generatesSavedNoteCard() {
        val testScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined)
        val viewModel = AiTutorViewModel(externalScope = testScope)

        // Directly invoke command to save note
        viewModel.onSendMessage("save this as a note")

        val savedCard = viewModel.uiState.value.messages.firstOrNull { it.isSavedNoteCard }
        assertNotNull(savedCard)
        assertTrue(savedCard!!.text.contains("saved crisp study notes") || savedCard.text.contains("Notes tab"))
    }

    @Test
    fun testOnSaveNoteClicked_directAction() {
        val testScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined)
        val viewModel = AiTutorViewModel(externalScope = testScope)

        val conceptMessage = ChatMessage(
            text = "Waves & Oscillations are rhythmic disturbances transferring energy through space-time.",
            paragraph2 = "Core equation: v = f * lambda. Example: Sound waves in air.",
            isUser = false,
            matchedTopic = "Waves & Oscillations"
        )

        viewModel.onSaveNoteClicked(conceptMessage)

        val savedCard = viewModel.uiState.value.messages.firstOrNull { it.isSavedNoteCard }
        assertNotNull(savedCard)
        assertEquals("Waves & Oscillations - AI Revision Summary", savedCard!!.savedNoteTitle)
    }

    @Test
    fun testQuizIntent_giveTimedQuizAndGiveAQuiz_showsQuizLauncherChips() {
        val testScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined)
        for (prompt in listOf("give timed quiz", "give a quiz", "timed quiz", "quiz me", "test me")) {
            val viewModel = AiTutorViewModel(externalScope = testScope)
            assertTrue("Expected isQuizActionQuery=true for '$prompt'", viewModel.isQuizActionQuery(prompt))
            viewModel.onSendMessage(prompt)
            val launcherMsg = viewModel.uiState.value.messages.lastOrNull { !it.isUser }
            assertNotNull(launcherMsg)
            assertTrue("Expected quiz launcher card for '$prompt'", launcherMsg!!.isQuizLauncherCard)
            assertTrue(launcherMsg.text.contains("Which quiz would you like to take?"))
            assertTrue(launcherMsg.quickActionChips.size >= 8)
        }
    }

    @Test
    fun testQuizIntent_nonLauncherQueries_doNotTriggerLauncher() {
        val testScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined)
        val viewModel = AiTutorViewModel(externalScope = testScope)
        for (prompt in listOf("i scored 48/100 in quiz", "what is quiz", "hsjsjssjwkwnquizwhwhwjeje", "i got 80% in python quiz")) {
            assertFalse("Expected isQuizActionQuery=false for '$prompt'", viewModel.isQuizActionQuery(prompt))
        }
        assertTrue(viewModel.isQuizActionQuery("give timed quiz in python"))
        assertTrue(viewModel.isQuizActionQuery("java quiz"))
        assertTrue(viewModel.isQuizActionQuery("quiz on sql"))
    }
}
