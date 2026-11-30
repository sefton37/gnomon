package ai.talkingrock.gnomon

/**
 * Pane wording that depends on whether Gnomon can see notifications at all. Pure, so tests can pin it: the text comes
 * from [Strings], and the structure (which string, which plural) is decided here.
 */
object Copy {
    fun needsYouEmpty(s: Strings, hasAccess: Boolean): String =
        s.text(if (hasAccess) R.string.needs_you_empty else R.string.needs_you_empty_no_access)

    fun needsYouTitle(s: Strings, hasAccess: Boolean, count: Int): String =
        if (hasAccess) s.count(R.plurals.needs_you_title, count, count) else s.text(R.string.needs_you_title_no_access)

    /** What a screen reader says for the needs-you title; without access the count is unknown, never zero. */
    fun needsYouDescription(s: Strings, hasAccess: Boolean, count: Int): String =
        if (hasAccess) needsYouTitle(s, true, count) else s.text(R.string.needs_you_unknown_description)

    fun heldBackTitle(s: Strings, hasAccess: Boolean, count: Int): String =
        if (hasAccess) s.count(R.plurals.held_back_title, count, count) else s.text(R.string.held_back_title_no_access)

    fun heldBackDescription(s: Strings, hasAccess: Boolean, count: Int): String =
        if (hasAccess) heldBackTitle(s, true, count) else s.text(R.string.held_back_unknown_description)

    fun heldBackBody(s: Strings, hasAccess: Boolean, count: Int): String = when {
        !hasAccess -> s.text(R.string.held_back_body_no_access)
        count == 0 -> s.text(R.string.held_back_body_none)
        else -> s.count(R.plurals.held_back_body, count, count)
    }

    /** The held-back list's title is the pane's title: the number is the length of the list. */
    fun heldListTitle(s: Strings, hasAccess: Boolean, count: Int): String = heldBackTitle(s, hasAccess, count)

    /** The held-back list when it has no rows: a real answer with access, "unknown" without it. */
    fun heldListEmpty(s: Strings, hasAccess: Boolean): String =
        s.text(if (hasAccess) R.string.held_list_empty else R.string.held_back_body_no_access)

    /**
     * The one-line reason for a notification. [app] is the app's name and [person] the person's, both taken from the
     * live notification at display time; the sentence is picked by code and is the same whatever the notification said.
     */
    fun reason(s: Strings, r: Reason, app: String, person: String): String = s.text(r.code.res, app, person)

    /** One line of "what Gnomon learned". [app] is the app's name; the channel is an identifier the app chose. */
    fun learnedLine(s: Strings, e: LearnedEntry, app: String): String {
        val channel = e.channel.ifEmpty { s.text(R.string.channel_unnamed) }
        return when (e.kind) {
            EntryKind.ALWAYS_SHOW -> s.text(R.string.learned_always_item, app, channel)
            EntryKind.INNER_CIRCLE -> s.text(R.string.learned_inner_item, app)
            EntryKind.NOT_IMPORTANT -> s.count(R.plurals.learned_muted_item, e.count, app, channel, e.count)
        }
    }

    fun setupTitle(s: Strings, steps: Int): String = s.count(R.plurals.setup_title, steps, steps)

    /** One notification's headline: title and text when both exist, whichever exists otherwise, else a stock line. */
    fun headline(s: Strings, title: String, text: String): String = when {
        title.isNotBlank() && text.isNotBlank() -> s.text(R.string.notification_headline, title, text)
        title.isNotBlank() -> title
        text.isNotBlank() -> text
        else -> s.text(R.string.notification_untitled)
    }
}
