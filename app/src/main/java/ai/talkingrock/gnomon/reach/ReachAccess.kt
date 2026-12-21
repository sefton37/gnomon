package ai.talkingrock.gnomon.reach

import ai.talkingrock.gnomon.EraSettings

/** What Android says about usage access for this app. Anything unreadable is UNKNOWN, and UNKNOWN is off. */
enum class UsageAccess { GRANTED, DENIED, UNKNOWN }

fun interface UsageAccessProbe {
    fun state(): UsageAccess
}

/**
 * The one gate in front of reach. Off by default. It is on only when the person turned it on here AND Android says usage
 * access is granted, asked fresh each time, so a revoke in Android settings is off at the next look. Turning it off, and
 * FORGET, delete the counts and the pending discovery proposals.
 */
class ReachAccess(
    private val settings: EraSettings,
    private val probe: UsageAccessProbe,
    private val reach: ReachStore,
    private val proposals: ProposalStore,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    fun active(): Boolean = enabled() && granted()

    /** The person's own choice, before Android's answer. */
    fun enabled(): Boolean = try {
        settings.read(KEY) == ON
    } catch (_: RuntimeException) {
        false
    }

    fun granted(): Boolean = try {
        probe.state() == UsageAccess.GRANTED
    } catch (_: Throwable) {
        false
    }

    /** Counting starts now: nothing from before the person said yes is ever read. Already on is left as it is. */
    fun turnOn() {
        if (enabled()) return
        settings.write(SINCE_KEY, clock().toString())
        settings.write(KEY, ON)
    }

    /**
     * Where the next read of usage events starts, or null when nothing may be read now: off, not granted, or nothing to read
     * yet. A revoke forgets the point, so a later grant counts from then on and never fills the gap. A point in the future
     * (the clock went back) starts over from now.
     */
    fun cursor(): Long? {
        if (!enabled()) return null
        if (!granted()) {
            settings.write(SINCE_KEY, "")
            return null
        }
        val now = clock()
        val since = since()
        if (since == null || since > now) {
            markSynced(now)
            return null
        }
        return since.takeIf { it < now }
    }

    /** The point the last read ended at, or null when the feature has not been turned on or access was revoked since. */
    fun since(): Long? = try {
        settings.read(SINCE_KEY)?.toLongOrNull()
    } catch (_: RuntimeException) {
        null
    }

    /** Written durably: the counts are already saved, so a read point lost to a dying process would count the same events twice. */
    fun markSynced(atMs: Long) {
        settings.writeDurable(SINCE_KEY, atMs.toString())
    }

    fun turnOff() {
        try {
            settings.write(KEY, OFF)
        } finally {
            wipe()
        }
    }

    fun forget() = turnOff()

    private fun wipe() {
        try {
            reach.clear()
        } finally {
            proposals.clear()
        }
    }

    companion object {
        const val KEY = "reach_usage"
        private const val SINCE_KEY = "reach_since"
        private const val ON = "on"
        private const val OFF = "off"
    }
}
