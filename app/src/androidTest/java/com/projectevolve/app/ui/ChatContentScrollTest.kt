package com.projectevolve.app.ui

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import com.projectevolve.app.data.ChatMessage
import org.junit.Rule
import org.junit.Test

/**
 * Regression tests for the v0.3.0 chat scrolling bug (every streamed token jumped the list back to the bottom).
 * Instrumented: needs a device or emulator. Run:  ./gradlew connectedDebugAndroidTest
 */
class ChatContentScrollTest {
    @get:Rule val rule = createComposeRule()

    private val history = (0 until 60).map {
        ChatMessage(id = it + 1L, role = if (it % 2 == 0) "user" else "assistant", text = "message $it")
    }

    @Test fun wholeHistoryCanBeReached() {
        rule.setContent {
            EvolveTheme { ChatContent(history, null, "test", onSend = {}, onStop = {}, onClear = {}) }
        }
        rule.onNodeWithText("message 59").assertIsDisplayed()          // newest is visible at the start
        rule.onNodeWithTag("chat_list").performScrollToNode(hasText("message 0"))
        rule.onNodeWithText("message 0").assertIsDisplayed()           // oldest is reachable
    }

    @Test fun streamingFollowsTheEndWhileTheUserIsAtTheBottom() {
        val streaming = mutableStateOf<String?>("stream-1")
        rule.setContent {
            EvolveTheme { ChatContent(history, streaming.value, "test", onSend = {}, onStop = {}, onClear = {}) }
        }
        for (n in 2..6) {
            streaming.value = "stream-$n"
            rule.waitForIdle()
            rule.onNodeWithText("stream-$n").assertIsDisplayed()
        }
    }

    @Test fun readingOlderMessagesIsNotInterruptedByNewTokensAndLatestButtonReturns() {
        val streaming = mutableStateOf<String?>("stream-1")
        rule.setContent {
            EvolveTheme { ChatContent(history, streaming.value, "test", onSend = {}, onStop = {}, onClear = {}) }
        }
        rule.onNodeWithTag("chat_list").performScrollToNode(hasText("message 0"))
        rule.waitForIdle()
        for (n in 2..8) {
            streaming.value = "stream-$n"
            rule.waitForIdle()
            rule.onNodeWithText("message 0").assertIsDisplayed()       // not pulled back to the bottom
        }
        rule.onNodeWithText("Latest", substring = true).assertIsDisplayed()
        rule.onNodeWithText("Latest", substring = true).performClick()
        rule.waitForIdle()
        rule.onNodeWithText("stream-8").assertIsDisplayed()            // back at the newest text
    }
}
