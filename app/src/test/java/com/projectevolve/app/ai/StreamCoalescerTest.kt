package com.projectevolve.app.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class StreamCoalescerTest {
    @Test fun firstChunkIsPublishedImmediately() {
        val c = StreamCoalescer(50) { 1_000L }
        assertEquals("a", c.append("a"))
    }

    @Test fun chunksInsideTheIntervalAreHeldButNeverLost() {
        var now = 1_000L
        val c = StreamCoalescer(50) { now }
        assertEquals("a", c.append("a"))
        now += 10
        assertNull(c.append("b"))
        now += 10
        assertNull(c.append("c"))
        assertEquals("abc", c.text())
    }

    @Test fun nextPublishAfterTheIntervalCarriesEverythingSoFar() {
        var now = 0L
        val c = StreamCoalescer(50) { now }
        c.append("a")
        now += 20; c.append("b")
        now += 40
        assertEquals("abc", c.append("c"))
    }

    @Test fun aClockAtZeroStillPublishesTheFirstChunk() {
        val c = StreamCoalescer(50) { 0L }
        assertEquals("x", c.append("x"))
    }

    @Test fun manyTokensPublishFarLessOftenThanTokens() {
        var now = 0L
        val c = StreamCoalescer(50) { now }
        var publishes = 0
        repeat(300) { now += 5; if (c.append("t") != null) publishes++ }  // 300 tokens over 1.5 s
        assertEquals(300, c.text().length)
        check(publishes in 25..35) { "expected about 30 publishes, got $publishes" }
    }
}
