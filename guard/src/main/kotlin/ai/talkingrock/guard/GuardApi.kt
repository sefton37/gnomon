package ai.talkingrock.guard

/**
 * The guard's public surface. One input in, one of two outcomes out: [GuardResult.Silent] or [GuardResult.Warning].
 * The engine never says a message is fine: silence means only that no rule fired.
 */

/** What the host knows about one message. No clock, no package name, no ids: the engine reads nothing else. */
data class GuardInput(
    val text: String,
    val title: String? = null,
    /** True when the sender is a saved contact, false when it is known not to be, null when the host cannot tell. */
    val senderSavedContact: Boolean? = null,
    /** Reserved for the host's own use; version 1 of the rules does not read it. */
    val appCategory: String? = null,
)

enum class Kind { SCAM, SPAM }

/** Why a warning was raised. The host maps each code to its own words; the codes carry no message text. */
enum class ReasonCode {
    PAYMENT_ASK, CREDENTIAL_ASK, OTP_SHARE_ASK, LOOKALIKE_LINK, SHORTENED_LINK, URGENCY, KNOWN_TEMPLATE,
    PRIZE_ADVANCE_FEE, AUTHORITY_CLAIM, SUBSCRIPTION_TRAP, UNKNOWN_SENDER, PROMO_BULK, MODEL_FLAG,
}

sealed interface GuardResult {
    /** No rule fired. This is the absence of a warning, never a statement about the message. */
    data object Silent : GuardResult

    data class Warning(val kind: Kind, val reasons: List<ReasonCode>, val packVersion: Int) : GuardResult
}

/** Whether the pattern pack handed to [Guard] was accepted. An invalid pack makes every assessment Silent. */
sealed interface PackStatus {
    data class Valid(val version: Int, val languages: List<String>, val shipped: List<String>) : PackStatus

    /** [code] is one of: oversize, malformed, schema, version, family, regex, provenance, weight, duplicate_id, entry. */
    data class Invalid(val code: String) : PackStatus
}
