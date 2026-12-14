package com.projectevolve.app.ai

/**
 * Collects streamed reply text and says when a snapshot is worth publishing to the UI.
 *
 * The model produces a few tokens per second on a phone; publishing the full text after every token copies the whole
 * reply each time and makes the chat list recompose per token. This publishes at most once per [minIntervalMs]. The full
 * text is always available from [text], so nothing is lost when a publish is skipped.
 */
class StreamCoalescer(
    private val minIntervalMs: Long = 50,
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000 }
) {
    private val sb = StringBuilder()
    private var lastPublishMs = 0L
    private var published = false

    /** Appends [chunk]. Returns the whole text so far when it is time to publish it, otherwise null. */
    fun append(chunk: String): String? {
        sb.append(chunk)
        val now = clockMs()
        if (!published || now - lastPublishMs >= minIntervalMs) {
            published = true
            lastPublishMs = now
            return sb.toString()
        }
        return null
    }

    /** Everything received so far. */
    fun text(): String = sb.toString()
}
