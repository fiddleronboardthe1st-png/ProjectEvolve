package com.projectevolve.app.ai

/**
 * Keeps a partial assistant reply from being saved as if it were a complete answer.
 * The marker is plain text at the end of the stored message, so the chat table needs no schema change.
 */
object ReplyMarker {
    const val INTERRUPTED = "\n\n[Reply interrupted before it finished]"

    /** The text to store for a reply, or null when there is nothing worth storing. */
    fun forStorage(text: String, completed: Boolean): String? {
        val t = text.trim()
        if (t.isEmpty()) return null
        return if (completed) t else t + INTERRUPTED
    }

    /** What to feed back to the model as history: the partial text without the marker. */
    fun forHistory(stored: String): String = stored.removeSuffix(INTERRUPTED)
}
