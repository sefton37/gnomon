package ai.talkingrock.gnomon.chat

import ai.talkingrock.gnomon.R
import ai.talkingrock.gnomon.Strings

/** Whether the on-device model can answer. Chat never produces an answer unless this is [Ready]. */
sealed interface ModelState {
    val canAnswer: Boolean get() = false

    /** No usable model file yet: the build carries no model, or it has not been copied out. */
    object Missing : ModelState

    /** The model is being copied to the app's own storage; [percent] is 0 to 100. */
    data class Preparing(val percent: Int) : ModelState

    /** The phone lacks the room to hold the model: [neededBytes] more are needed, [freeBytes] are free. */
    data class LowStorage(val neededBytes: Long, val freeBytes: Long) : ModelState

    object Ready : ModelState {
        override val canAnswer: Boolean get() = true
    }

    object Failed : ModelState
}

/** Room kept free beyond the model itself, so a full phone does not fail half way. */
const val STORAGE_MARGIN_BYTES = 200_000_000L

/** The state for a model of [expectedBytes] of which [haveBytes] sit on the phone, with [freeBytes] of room left. */
fun modelStateOf(expectedBytes: Long, haveBytes: Long, freeBytes: Long, copying: Boolean): ModelState = when {
    expectedBytes <= 0 -> ModelState.Missing
    haveBytes == expectedBytes -> ModelState.Ready
    copying -> ModelState.Preparing((haveBytes * 100 / expectedBytes).toInt().coerceIn(0, 99))
    freeBytes < expectedBytes - haveBytes + STORAGE_MARGIN_BYTES -> ModelState.LowStorage(expectedBytes - haveBytes + STORAGE_MARGIN_BYTES, freeBytes)
    else -> ModelState.Missing
}

/** The sentence shown in place of an answer while the model cannot answer. */
fun ModelState.statusText(s: Strings): String = when (this) {
    ModelState.Missing -> s.text(R.string.model_missing)
    is ModelState.Preparing -> s.text(R.string.model_preparing, percent)
    is ModelState.LowStorage -> s.text(R.string.model_low_storage, (neededBytes / 1_000_000L).toInt())
    ModelState.Ready -> s.text(R.string.model_ready)
    ModelState.Failed -> s.text(R.string.model_failed)
}
