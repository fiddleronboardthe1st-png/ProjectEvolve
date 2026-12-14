package com.projectevolve.app.ai

/**
 * Turns stored chat rows into the turns sent to the model.
 *
 * Why this exists: the rows are not always a clean user/assistant alternation. A reply that failed or was stopped before
 * it produced text leaves two user messages in a row, a "no model loaded" notice does the same, and the last 20 rows can
 * start with an assistant message. Chat templates (and the models trained on them) expect strict alternation that starts
 * with a user turn, so the history is normalised here instead of being passed through as stored.
 */
object HistoryBuilder {
    /**
     * [rows] are (role, storedText) pairs, oldest first. Roles other than "user" and "assistant" are ignored.
     * Stored assistant text is reduced to its visible part (no reasoning block, no "interrupted" marker). Rows with no
     * text are dropped, neighbours with the same role are merged, and leading assistant turns are removed.
     */
    fun build(system: String, rows: List<Pair<String, String>>): List<ChatTurn> {
        val merged = ArrayList<ChatTurn>()
        for ((role, stored) in rows) {
            val r = if (role == "user" || role == "assistant") role else continue
            val raw = if (r == "assistant") ReasoningText.visible(ReplyMarker.forHistory(stored)) else stored
            val text = raw.trim()
            if (text.isEmpty()) continue
            val last = merged.lastOrNull()
            if (last != null && last.role == r) {
                merged[merged.size - 1] = ChatTurn(r, last.content + "\n\n" + text)
            } else {
                merged += ChatTurn(r, text)
            }
        }
        while (merged.isNotEmpty() && merged.first().role != "user") merged.removeAt(0)
        return listOf(ChatTurn("system", system)) + merged
    }

    /**
     * Removes the oldest exchange (a user turn and the reply after it) from [turns], keeping the system turn first and a
     * user turn next. Returns null when nothing but the latest message would be left, meaning it cannot be shortened.
     */
    fun dropOldestExchange(turns: List<ChatTurn>): List<ChatTurn>? {
        var rest = turns.drop(1)
        if (rest.size <= 1) return null
        rest = rest.drop(if (rest.size > 2 && rest[1].role == "assistant") 2 else 1)
        while (rest.isNotEmpty() && rest.first().role != "user") rest = rest.drop(1)
        return if (rest.isEmpty()) null else turns.take(1) + rest
    }
}
