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

    fun setupTitle(s: Strings, steps: Int): String = s.count(R.plurals.setup_title, steps, steps)

    /** One notification's headline: title and text when both exist, whichever exists otherwise, else a stock line. */
    fun headline(s: Strings, title: String, text: String): String = when {
        title.isNotBlank() && text.isNotBlank() -> s.text(R.string.notification_headline, title, text)
        title.isNotBlank() -> title
        text.isNotBlank() -> text
        else -> s.text(R.string.notification_untitled)
    }
}
