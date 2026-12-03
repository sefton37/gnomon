package ai.talkingrock.guard

/** The closed label set a model may answer with. There is no label that clears a message. */
enum class ModelLabel { SCAM, SPAM, NONE }

/**
 * An optional model slot. The engine asks it only about messages the rules left silent, and it can only ADD a
 * warning: a label of NONE, an exception, or an error all leave the rules' silence in place. The engine reads no
 * clock, so a classifier must bound its own run time (a model that cannot answer in time should return NONE).
 * [signalCodes] are the weak signals the rules saw, which did not add up to a warning.
 */
fun interface Classifier {
    fun label(text: String, signalCodes: List<ReasonCode>): ModelLabel
}
