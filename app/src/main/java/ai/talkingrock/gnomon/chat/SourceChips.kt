package ai.talkingrock.gnomon.chat

/** One source under an answer: the remembered message it came from, by the day and the chat. Never parsed from model text. */
data class SourceChip(val itemId: Long, val whenMs: Long, val chatTitle: String)

/** The chips for the items the assembler put in the prompt, in prompt order, one per item. */
fun sourcesFor(used: List<RecalledItem>): List<SourceChip> =
    used.distinctBy { it.id }.map { SourceChip(it.id, it.whenMs, it.chatTitle) }
