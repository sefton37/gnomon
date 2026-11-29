package ai.talkingrock.gnomon

enum class SetupStep { HOME, LISTENER }

/** What is still missing, derived from the live role and listener state each time. Nothing is stored. */
data class SetupState(val homeHeld: Boolean, val listenerEnabled: Boolean) {
    val missing: List<SetupStep>
        get() = buildList {
            if (!homeHeld) add(SetupStep.HOME)
            if (!listenerEnabled) add(SetupStep.LISTENER)
        }

    val complete: Boolean get() = missing.isEmpty()
}
