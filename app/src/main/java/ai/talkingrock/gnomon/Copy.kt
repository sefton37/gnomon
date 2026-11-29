package ai.talkingrock.gnomon

/** Pane wording that depends on whether Gnomon can see notifications at all. Pure, so tests can pin it. */
object Copy {
    fun needsYouEmpty(hasAccess: Boolean): String =
        if (hasAccess) "Nothing needs you right now." else "Gnomon can't see notifications yet. Allow access to fill this list."

    fun heldBackTitle(hasAccess: Boolean, count: Int): String = if (hasAccess) "HELD BACK $count" else "HELD BACK -"

    fun heldBackBody(hasAccess: Boolean, count: Int): String = when {
        !hasAccess -> "Unknown until Gnomon has notification access."
        count == 0 -> "None held back."
        else -> "$count more held back from this list. They stay in your notification shade."
    }
}
