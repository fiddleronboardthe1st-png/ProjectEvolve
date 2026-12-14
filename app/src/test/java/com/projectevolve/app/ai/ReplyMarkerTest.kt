package com.projectevolve.app.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReplyMarkerTest {
    @Test
    fun aCompletedReplyIsStoredAsIsWithoutAMarker() {
        assertEquals("Hello there.", ReplyMarker.forStorage("  Hello there.\n", completed = true))
    }

    @Test
    fun aPartialReplyIsAlwaysMarkedAsInterrupted() {
        val stored = ReplyMarker.forStorage("The answer is", completed = false)!!
        assertTrue(stored.startsWith("The answer is"))
        assertTrue(stored.endsWith(ReplyMarker.INTERRUPTED))
        assertTrue(stored.contains("interrupted"))
    }

    @Test
    fun anEmptyReplyIsNotStoredEitherWay() {
        assertNull(ReplyMarker.forStorage("   \n", completed = true))
        assertNull(ReplyMarker.forStorage("", completed = false))
    }

    @Test
    fun historyDropsTheMarkerButKeepsThePartialText() {
        val stored = ReplyMarker.forStorage("Half an ans", completed = false)!!
        assertEquals("Half an ans", ReplyMarker.forHistory(stored))
        assertEquals("Complete text", ReplyMarker.forHistory("Complete text"))
    }

    @Test
    fun aMarkerLookalikeInTheMiddleOfAReplyIsLeftAlone() {
        val text = "see " + ReplyMarker.INTERRUPTED + " and more"
        assertEquals(text, ReplyMarker.forHistory(text))
        assertFalse(ReplyMarker.forStorage(text, completed = true)!!.endsWith(ReplyMarker.INTERRUPTED))
    }
}
