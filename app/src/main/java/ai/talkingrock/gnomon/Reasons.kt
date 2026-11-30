package ai.talkingrock.gnomon

import androidx.annotation.StringRes

/**
 * Why a notification is on the needs-you list, or why it is held back. Every code is one resource sentence
 * (`reason_*` in strings.xml, each with a translator comment). The sentence is chosen by code from structure and stored
 * counts; no model writes it and no notification text is read. The person's name and the app's name are filled in at
 * display time from the live notification, so storage never holds them.
 */
enum class ReasonCode(@StringRes val res: Int, val held: Boolean = false) {
    INNER_MARKED(R.string.reason_inner_marked),
    INNER_LEARNED(R.string.reason_inner_learned),
    ALWAYS_SHOW(R.string.reason_always_show),
    USUALLY_OPENS(R.string.reason_usually_opens),
    CONVERSATION(R.string.reason_conversation),
    SAVED_CONTACT(R.string.reason_saved_contact),
    CALL(R.string.reason_call),
    ALARM(R.string.reason_alarm),
    REMINDER(R.string.reason_reminder),
    EVENT(R.string.reason_event),
    URGENT(R.string.reason_urgent),
    LEARNED_OPENED(R.string.reason_learned_opened),
    HELD_NOT_IMPORTANT(R.string.reason_held_not_important, held = true),
    HELD_LOW_IMPORTANCE(R.string.reason_held_low_importance, held = true),
    HELD_PROMOTIONAL(R.string.reason_held_promotional, held = true),
    HELD_POSTING_A_LOT(R.string.reason_held_posting_a_lot, held = true),
    HELD_LEARNED_LOW(R.string.reason_held_learned_low, held = true),
    HELD_OVER_LIMIT(R.string.reason_held_over_limit, held = true),
    HELD_UNKNOWN(R.string.reason_held_unknown, held = true),
}

/** One explanation: a code and nothing else, so it compares equal whatever words the notification carried. */
data class Reason(val code: ReasonCode)

/** What the stored counts say about a person, as the reasons and the inner circle need it. */
data class PersonFacts(val opens: Int, val seen: Int, val medianLatencyMin: Int?) {
    /** Three or more opens, and at least 60 percent of that person's notifications opened. */
    val usuallyOpens: Boolean get() = opens >= 3 && opens * 100 >= 60 * seen

    /** Learned inner circle: three or more opens, a median open latency of ten minutes or less, half of them opened. */
    val learnedInner: Boolean
        get() = opens >= 3 && opens * 2 >= seen && medianLatencyMin != null && medianLatencyMin <= 10
}
