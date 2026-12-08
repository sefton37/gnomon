package ai.talkingrock.gnomon.chat

/** The part of a conversation that stays word for word, and the part that has fallen out of the window. */
class WindowSplit(val older: List<Exchange>, val kept: List<Exchange>)

object SessionWindow {
    private fun cost(e: Exchange, counter: TokenCounter) = counter.count(e.user) + counter.count(e.assistant)

    /** The newest exchanges that fit [Budget.EXCHANGES]. The last exchange is always kept, however long. */
    fun split(all: List<Exchange>, counter: TokenCounter): WindowSplit {
        var spent = 0
        var from = all.size
        for (i in all.indices.reversed()) {
            spent += cost(all[i], counter)
            if (spent > Budget.EXCHANGES && from < all.size) break
            from = i
        }
        return WindowSplit(all.subList(0, from), all.subList(from, all.size))
    }
}

/** True when the exchanges no longer fit their share of the window, so the older ones must be summarised. */
fun needsRollingSummary(exchanges: List<Exchange>, counter: TokenCounter): Boolean =
    exchanges.sumOf { counter.count(it.user) + counter.count(it.assistant) } > Budget.EXCHANGES
