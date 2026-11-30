package ai.talkingrock.gnomon

enum class SetupStep { HOME, LISTENER }

/**
 * What is still missing, derived from the live role and listener state each time. Nothing is stored.
 * [listenerEnabled] is the setting the person turned on; [connected] is whether the system has the listener bound right
 * now. Gnomon can see notifications only when both hold ([hasAccess]); the setup steps follow the setting alone.
 */
data class SetupState(val homeHeld: Boolean, val listenerEnabled: Boolean, val connected: Boolean = true) {
    val missing: List<SetupStep>
        get() = buildList {
            if (!homeHeld) add(SetupStep.HOME)
            if (!listenerEnabled) add(SetupStep.LISTENER)
        }

    val complete: Boolean get() = missing.isEmpty()

    val hasAccess: Boolean get() = listenerEnabled && connected
}
