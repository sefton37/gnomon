package ai.talkingrock.gnomon.play

import ai.talkingrock.gnomon.R
import ai.talkingrock.gnomon.SensitiveScreens
import ai.talkingrock.gnomon.Strings
import androidx.annotation.StringRes

/** The four tabs of THE PLAY. */
enum class PlayTab(@StringRes val label: Int, val tag: String) {
    STORY(R.string.play_tab_story, "play_tab_story"),
    ACTS(R.string.play_tab_acts, "play_tab_acts"),
    PEOPLE(R.string.play_tab_people, "play_tab_people"),
    NOW(R.string.play_tab_now, "play_tab_now"),
}

/** The footer's actions. K1 has these two and no others. */
enum class PlayAction(@StringRes val label: Int, val tag: String) {
    EXPORT(R.string.play_action_export, "play_btn_export"),
    FORGET(R.string.play_action_forget, "play_btn_forget"),
}

/** The staging banner: how many suggestions wait in the tray. */
data class PlayBanner(val count: Int)

/**
 * What THE PLAY shows, apart from the cards: its tabs, its footer and the staging banner. The Compose screen only draws this,
 * so what the screen promises is tested without a screen.
 */
class PlayScreenState private constructor(val pending: Int) {
    val tabs: List<PlayTab> = PlayTab.values().toList()
    val startTab: PlayTab = PlayTab.STORY
    val footer: List<PlayAction> = PlayAction.values().toList()
    val banner: PlayBanner? = if (pending > 0) PlayBanner(pending) else null

    fun bannerText(strings: Strings): String? = banner?.let { strings.count(R.plurals.play_banner, it.count, it.count) }

    companion object {
        const val SENSITIVE_ID = SensitiveScreens.PLAY

        fun from(pendingProposals: Int): PlayScreenState = PlayScreenState(pendingProposals.coerceAtLeast(0))
    }
}
