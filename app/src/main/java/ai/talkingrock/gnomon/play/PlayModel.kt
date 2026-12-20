package ai.talkingrock.gnomon.play

/**
 * The Play kernel's vocabulary (spec K1 / S31). Plain Kotlin, no Android class: the same code runs on the phone over SQLCipher
 * and in the JVM unit tests over a plain SQLite file, both through [PlayDb].
 */

/** The small SQL port the kernel runs on. The phone backs it with the memory's SQLCipher handle, so there is one file, one key, one compact. */
interface PlayDb {
    fun exec(sql: String, vararg args: Any?)
    fun rows(sql: String, vararg args: Any?): List<List<Any?>>

    /** Runs [block] as one transaction; a nested call joins the open one. An exception rolls everything back. */
    fun <T> inTransaction(block: () -> T): T

    /** Merges the full-text indexes and rewrites the file so deleted text is not left behind (the memory's compact). Never inside a transaction. */
    fun compact()
}

/** How far a write is trusted. The order is the ladder: SIGNED > POLICY > OBSERVED > CLAIM. A CLAIM may only ever be a proposal. */
enum class Rung(val db: String) {
    CLAIM("claim"), OBSERVED("observed"), POLICY("policy"), SIGNED("signed");

    companion object {
        fun of(db: String): Rung = values().first { it.db == db }
    }
}

/** Who made a write. Stored with every op. */
enum class Actor(val db: String) {
    USER("user"), DEVICE("device"), MODEL_PROPOSAL("model_proposal");

    companion object {
        fun of(db: String): Actor = values().first { it.db == db }
    }
}

enum class PlayKind(val db: String) {
    ACT("act"), FACT("fact"), RULE("rule"), PERSON("person"), SCENE("scene");

    companion object {
        fun of(db: String): PlayKind = values().first { it.db == db }
    }
}

enum class ActStatus(val db: String) {
    ACTIVE("active"), ARCHIVED("archived");

    companion object {
        fun of(db: String): ActStatus = values().first { it.db == db }
    }
}

enum class FactKind(val db: String) {
    FACT("fact"), DECISION("decision"), PREFERENCE("preference");

    companion object {
        fun of(db: String): FactKind = values().firstOrNull { it.db == db } ?: FACT
    }
}

/** What a caller asks the referee to store. The referee cleans the words and checks the limits; the caller does not. */
sealed interface PlayDraft {
    val kind: PlayKind

    data class Act(val title: String, val intent: String = "") : PlayDraft {
        override val kind get() = PlayKind.ACT
    }

    data class Fact(val actId: Long, val text: String, val factKind: FactKind = FactKind.FACT) : PlayDraft {
        override val kind get() = PlayKind.FACT
    }

    data class Rule(
        val scope: String,
        val predicateKind: String,
        val paramsJson: String,
        val label: String,
        val enabled: Boolean = true,
    ) : PlayDraft {
        override val kind get() = PlayKind.RULE
    }

    data class Person(val displayLabel: String, val note: String = "", val innerCircle: Boolean = false) : PlayDraft {
        override val kind get() = PlayKind.PERSON
    }

    data class Scene(val actId: Long, val title: String, val dueAtMs: Long? = null) : PlayDraft {
        override val kind get() = PlayKind.SCENE
    }
}

/** A typed edge between two entities, for example a person involved in an act. */
data class PlayLink(val fromKind: PlayKind, val fromId: Long, val rel: String, val toKind: PlayKind, val toId: Long)

/** Why the referee turned a write away. Every refusal is typed; none appends to the log. */
sealed interface Rejection {
    /** The writer's basis version is not the current one; [currentVersion] is what it is now. */
    data class StaleBasis(val currentVersion: Long) : Rejection
    object LowerTrust : Rejection
    object ClaimOnlyProposes : Rejection
    object ProtectedRoot : Rejection
    object NotFound : Rejection
    object Tainted : Rejection
    object TooLong : Rejection
    object TooMany : Rejection
    /** The proposals tray is full: nothing more is taken until the owner reviews it. */
    object TrayFull : Rejection
    object Empty : Rejection
    object Forgotten : Rejection
    object Duplicate : Rejection
    object NotEmpty : Rejection
    object BadDraft : Rejection
    object NotUndoable : Rejection
}

sealed interface Outcome {
    data class Accepted(val entityId: Long, val version: Long, val opId: Long) : Outcome
    data class Rejected(val rejection: Rejection) : Outcome
    data class Proposed(val proposalId: Long) : Outcome
}

data class PlayAct(val id: Long, val title: String, val intent: String, val status: ActStatus, val trust: Rung, val version: Long)
data class PlayFact(val id: Long, val actId: Long, val text: String, val kind: FactKind, val trust: Rung, val sourceRef: String, val version: Long)
data class PlayRule(
    val id: Long, val scope: String, val predicateKind: String, val paramsJson: String, val label: String, val enabled: Boolean,
    val trust: Rung, val version: Long,
)
data class PlayPerson(val id: Long, val displayLabel: String, val note: String, val innerCircle: Boolean, val trust: Rung, val version: Long)
data class PlayScene(val id: Long, val actId: Long, val title: String, val dueAtMs: Long?, val trust: Rung, val version: Long)

/** A suggestion waiting in the tray. It is always a claim and lives in no entity table until the owner keeps it. */
data class Proposal(val id: Long, val kind: PlayKind, val payloadJson: String, val trust: Rung, val sourceRef: String, val why: String, val createdMs: Long)

/** One line of the append-only log. [payloadJson] is the tombstone {"redacted":true} after a forget. */
data class PlayOpRow(
    val opId: Long, val opType: String, val kind: PlayKind, val entityId: Long, val basisVersion: Long?, val trust: Rung,
    val actor: Actor, val sourceRef: String, val payloadJson: String, val whenMs: Long,
)

/** One card the full-text index found: [text] is the stored words, [title] the act it sits in (or Your Story). */
data class PlayHit(val kind: PlayKind, val id: Long, val text: String, val actId: Long?, val whenMs: Long)

data class MigrationResult(val migrated: Int)
