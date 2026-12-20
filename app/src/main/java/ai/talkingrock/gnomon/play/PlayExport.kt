package ai.talkingrock.gnomon.play

/**
 * The open book (spec K1 / S31): everything in the Play as plain JSON and as Markdown, for a file the owner picks through the
 * system file dialog. The JSON starts with a schema header that names the format and its version. Proposals are left out
 * unless asked for. A forgotten card is not in it, and neither are the words of its ops (their payloads are tombstones).
 */
object PlayExport {
    const val SCHEMA = "gnomon-play"
    const val SCHEMA_VERSION = 1

    fun json(kernel: PlayKernel, includeProposals: Boolean = false): String {
        val doc = linkedMapOf<String, Any?>(
            "schema" to SCHEMA,
            "version" to SCHEMA_VERSION,
            "exported_ms" to kernel.now(),
            "acts" to kernel.acts().map { mapOf("id" to it.id, "title" to it.title, "intent" to it.intent, "status" to it.status.db, "trust" to it.trust.db, "version" to it.version) },
            "facts" to kernel.facts().map { mapOf("id" to it.id, "act_id" to it.actId, "text" to it.text, "kind" to it.kind.db, "trust" to it.trust.db, "source" to it.sourceRef, "version" to it.version) },
            "rules" to kernel.rules().map {
                mapOf("id" to it.id, "scope" to it.scope, "predicate_kind" to it.predicateKind, "params" to (PlayJson.parseObject(it.paramsJson) ?: it.paramsJson), "label" to it.label, "enabled" to it.enabled, "trust" to it.trust.db, "version" to it.version)
            },
            "people" to kernel.people().map { mapOf("id" to it.id, "label" to it.displayLabel, "note" to it.note, "inner_circle" to it.innerCircle, "trust" to it.trust.db, "version" to it.version) },
            "scenes" to kernel.scenes().map { mapOf("id" to it.id, "act_id" to it.actId, "title" to it.title, "due_at_ms" to it.dueAtMs, "trust" to it.trust.db, "version" to it.version) },
            "links" to kernel.links().map { mapOf("from_kind" to it.fromKind.db, "from_id" to it.fromId, "rel" to it.rel, "to_kind" to it.toKind.db, "to_id" to it.toId) },
            "ops" to kernel.ops().map {
                mapOf(
                    "op_id" to it.opId, "type" to it.opType, "kind" to it.kind.db, "entity_id" to it.entityId, "basis_version" to it.basisVersion,
                    "trust" to it.trust.db, "actor" to it.actor.db, "source" to it.sourceRef, "payload" to (PlayJson.parseObject(it.payloadJson) ?: it.payloadJson), "when_ms" to it.whenMs,
                )
            },
        )
        if (includeProposals) {
            doc["proposals"] = kernel.proposals().map { mapOf("id" to it.id, "kind" to it.kind.db, "payload" to (PlayJson.parseObject(it.payloadJson) ?: it.payloadJson), "source" to it.sourceRef) }
        }
        return PlayJson.write(doc, pretty = true) + "\n"
    }

    fun markdown(kernel: PlayKernel): String = buildString {
        val acts = kernel.acts()
        val facts = kernel.facts()
        val scenes = kernel.scenes()
        fun act(a: PlayAct, heading: String) {
            append(heading).append(' ').append(a.title).append('\n')
            if (a.intent.isNotEmpty()) append('\n').append(a.intent).append('\n')
            if (a.status == ActStatus.ARCHIVED) append("\n(archived)\n")
            val own = facts.filter { it.actId == a.id }
            if (own.isNotEmpty()) {
                append('\n')
                own.forEach { append("- ").append(it.text).append('\n') }
            }
            val sc = scenes.filter { it.actId == a.id }
            if (sc.isNotEmpty()) {
                append("\nScenes\n\n")
                sc.forEach { append("- ").append(it.title).append('\n') }
            }
            append('\n')
        }
        // Your Story first, then every other act.
        act(acts.first { it.id == 0L }, "#")
        acts.filter { it.id != 0L }.forEach { act(it, "##") }
        val people = kernel.people()
        if (people.isNotEmpty()) {
            append("## People\n\n")
            people.forEach { p -> append("- ").append(p.displayLabel).append(if (p.note.isEmpty()) "" else ": " + p.note).append('\n') }
            append('\n')
        }
        val rules = kernel.rules()
        if (rules.isNotEmpty()) {
            append("## Rules\n\n")
            rules.forEach { r -> append("- ").append(r.label).append(if (r.enabled) "" else " (off)").append('\n') }
            append('\n')
        }
    }
}
