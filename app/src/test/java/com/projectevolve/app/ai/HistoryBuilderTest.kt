package com.projectevolve.app.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HistoryBuilderTest {
    private fun roles(t: List<ChatTurn>) = t.map { it.role }

    @Test fun systemTurnComesFirst() {
        val t = HistoryBuilder.build("SYS", listOf("user" to "hi"))
        assertEquals(listOf(ChatTurn("system", "SYS"), ChatTurn("user", "hi")), t)
    }

    @Test fun consecutiveUserMessagesAreMergedBecauseAFailedReplyLeavesNoAssistantTurn() {
        val t = HistoryBuilder.build("S", listOf("user" to "first", "user" to "second"))
        assertEquals(listOf("system", "user"), roles(t))
        assertEquals("first\n\nsecond", t[1].content)
    }

    @Test fun leadingAssistantTurnsAreDropped() {
        val t = HistoryBuilder.build("S", listOf("assistant" to "orphan", "user" to "q"))
        assertEquals(listOf("system", "user"), roles(t))
    }

    @Test fun interruptedMarkerAndReasoningAreRemovedFromStoredReplies() {
        val stored = "<think>plan</think>Partial answer" + ReplyMarker.INTERRUPTED
        val t = HistoryBuilder.build("S", listOf("user" to "q", "assistant" to stored, "user" to "next"))
        assertEquals("Partial answer", t[2].content)
    }

    @Test fun replyThatWasOnlyReasoningIsDroppedAndNeighboursMerge() {
        val t = HistoryBuilder.build("S", listOf("user" to "a", "assistant" to "<think>only thoughts", "user" to "b"))
        assertEquals(listOf("system", "user"), roles(t))
        assertEquals("a\n\nb", t[1].content)
    }

    @Test fun otherRolesAndBlankRowsAreIgnored() {
        val t = HistoryBuilder.build("S", listOf("system" to "notice", "user" to "  ", "user" to "q"))
        assertEquals(listOf(ChatTurn("system", "S"), ChatTurn("user", "q")), t)
    }

    @Test fun normalAlternationIsKept() {
        val t = HistoryBuilder.build("S", listOf("user" to "1", "assistant" to "a", "user" to "2"))
        assertEquals(listOf("system", "user", "assistant", "user"), roles(t))
    }

    @Test fun dropOldestExchangeRemovesAUserAndItsReply() {
        val t = HistoryBuilder.build("S", listOf("user" to "1", "assistant" to "a", "user" to "2", "assistant" to "b", "user" to "3"))
        val shorter = HistoryBuilder.dropOldestExchange(t)!!
        assertEquals(listOf("system", "user", "assistant", "user"), roles(shorter))
        assertEquals("2", shorter[1].content)
    }

    @Test fun dropOldestExchangeKeepsAUserTurnFirstAndGivesUpAtTheLatestMessage() {
        val t = HistoryBuilder.build("S", listOf("user" to "1", "assistant" to "a", "user" to "2"))
        val once = HistoryBuilder.dropOldestExchange(t)!!
        assertEquals(listOf("system", "user"), roles(once))
        assertEquals("2", once[1].content)
        assertNull(HistoryBuilder.dropOldestExchange(once))
    }
}
