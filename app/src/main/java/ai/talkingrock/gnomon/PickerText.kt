package ai.talkingrock.gnomon

/**
 * The era picker's text, from resources. The registry ([Era]) still holds the English name, decade and depth line that
 * its own tests pin; this maps each era id to the matching resource so a translation can change what is shown. A test
 * pins that the English resources equal the registry, so the two cannot drift. An era with no mapping shows the
 * registry's own text rather than nothing.
 */
object PickerText {
    fun title(s: Strings): String = s.text(R.string.era_title)

    fun close(s: Strings): String = s.text(R.string.button_close)

    fun label(s: Strings, era: Era): String = when (era.id) {
        "phosphor70" -> s.text(R.string.era_phosphor70_label)
        "home4" -> s.text(R.string.era_home4_label)
        "console8" -> s.text(R.string.era_console8_label)
        "field16" -> s.text(R.string.era_field16_label)
        else -> era.label
    }

    fun years(s: Strings, era: Era): String = when (era.id) {
        "phosphor70" -> s.text(R.string.era_phosphor70_years)
        "home4" -> s.text(R.string.era_home4_years)
        "console8" -> s.text(R.string.era_console8_years)
        "field16" -> s.text(R.string.era_field16_years)
        else -> era.years
    }

    fun depth(s: Strings, era: Era): String = when (era.id) {
        "phosphor70" -> s.text(R.string.era_phosphor70_depth)
        "home4" -> s.text(R.string.era_home4_depth)
        "console8" -> s.text(R.string.era_console8_depth)
        "field16" -> s.text(R.string.era_field16_depth)
        else -> era.depth
    }

    /** The picker's one line under a name: the decade and the depth. */
    fun yearsAndDepth(s: Strings, era: Era): String = s.text(R.string.era_years_depth, years(s, era), depth(s, era))
}
