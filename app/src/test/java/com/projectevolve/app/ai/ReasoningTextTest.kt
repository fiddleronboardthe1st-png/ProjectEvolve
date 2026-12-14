package com.projectevolve.app.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Same vectors as app/src/main/cpp/host_tests/evolve_text_test.cpp: stored text and streamed text follow one rule set. */
class ReasoningTextTest {
    private fun v(s: String) = ReasoningText.visible(s)

    @Test fun plainTextIsUnchanged() = assertEquals("Hello world", v("Hello world"))

    @Test fun blockIsRemoved() = assertEquals("Answer", v("<think>secret plan</think>Answer"))

    @Test fun blankLinesAfterTheBlockAreNotShown() = assertEquals("Answer", v("<think>secret plan</think>\n\nAnswer"))

    @Test fun onlyTheBlockIsRemovedFromTheMiddle() = assertEquals("Before  after", v("Before <think>hidden</think> after"))

    @Test fun severalBlocks() = assertEquals("One two  three", v("One <think>x</think>two <think>y</think> three"))

    @Test fun leadingWhitespaceIsSkippedOnlyAtTheStart() = assertEquals("Leading space", v("\n\n  Leading space"))

    @Test fun otherAngleBracketTextIsKept() = assertEquals("a < b and <b>bold</b>", v("a < b and <b>bold</b>"))

    @Test fun blockThatNeverClosesHidesTheRestAndInventsNothing() = assertEquals("", v("<think>ran out of tokens while thinking"))

    @Test fun textBeforeAnUnclosedBlockIsKept() = assertEquals("Start", v("Start<think>never closed"))

    @Test fun loneClosingMarkerIsDroppedAndEarlierTextKept() = assertEquals("text more", v("text</think> more"))

    @Test fun partialTagAtTheEndIsRealText() = assertEquals("The tag <thi", v("The tag <thi"))

    @Test fun multibyteTextSurvives() = assertEquals("Café €", v("<think>résumé</think>Café €"))

    @Test fun onlyHiddenReasoningIsDetected() {
        assertTrue(ReasoningText.isOnlyHiddenReasoning("<think>just thinking"))
        assertTrue(ReasoningText.isOnlyHiddenReasoning("<think>done</think>\n"))
        assertFalse(ReasoningText.isOnlyHiddenReasoning("<think>done</think>Answer"))
        assertFalse(ReasoningText.isOnlyHiddenReasoning("Plain"))
        assertFalse(ReasoningText.isOnlyHiddenReasoning(""))
    }
}
