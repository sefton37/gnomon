package ai.talkingrock.gnomon

/** What the arrange sheet and the TalkBack actions menu can do to one pinned entry. */
sealed interface ArrangeAction {
    object MoveEarlier : ArrangeAction
    object MoveLater : ArrangeAction
    object Unpin : ArrangeAction
    object RenameFolder : ArrangeAction
    object RemoveFromFolder : ArrangeAction

    /** Put the app in the folder at [folderSlot]. */
    data class AddToFolder(val folderSlot: Int) : ArrangeAction

    /** Make a new folder of the app and the app at [partnerSlot]. */
    data class NewFolder(val partnerSlot: Int) : ArrangeAction
}

/** The entry an arrange action is about: a slot on the page, or an app inside the folder at [folderSlot]. */
sealed interface ArrangeTarget {
    data class OnPage(val slot: Int) : ArrangeTarget
    data class InFolder(val folderSlot: Int, val key: String) : ArrangeTarget
}

/**
 * The actions that make sense for [target] in [layout], in the order the sheet lists them. Nothing is offered that
 * would do nothing: no MOVE EARLIER on the first entry, no MOVE LATER on the last, no folder that is full.
 */
fun arrangeActions(layout: HomeLayout, target: ArrangeTarget): List<ArrangeAction> {
    val out = ArrayList<ArrangeAction>()
    when (target) {
        is ArrangeTarget.InFolder -> {
            if (!layout.isFull) out += ArrangeAction.RemoveFromFolder
            out += ArrangeAction.Unpin
        }
        is ArrangeTarget.OnPage -> {
            val slots = layout.slots
            val slot = target.slot
            val here = slots.getOrNull(slot) ?: return out
            if (slot > 0) out += ArrangeAction.MoveEarlier
            if (slot < slots.lastIndex) out += ArrangeAction.MoveLater
            if (here is Slot.Folder) {
                out += ArrangeAction.RenameFolder
            } else {
                slots.forEachIndexed { i, s ->
                    if (s is Slot.Folder && s.keys.size < LayoutLimits.MAX_PER_FOLDER) out += ArrangeAction.AddToFolder(i)
                }
                val partner = listOf(slot + 1, slot - 1).firstOrNull { slots.getOrNull(it) is Slot.App }
                if (partner != null) out += ArrangeAction.NewFolder(partner)
                out += ArrangeAction.Unpin
            }
        }
    }
    return out
}

/** The layout after [action] on [target]. Renaming changes nothing here: the folder pane edits the name. */
fun applyArrange(layout: HomeLayout, target: ArrangeTarget, action: ArrangeAction): HomeLayout = when (target) {
    is ArrangeTarget.InFolder -> when (action) {
        ArrangeAction.RemoveFromFolder -> layout.removeFromFolder(target.folderSlot, target.key)
        ArrangeAction.Unpin -> layout.unpin(target.key)
        else -> layout
    }
    is ArrangeTarget.OnPage -> when (action) {
        ArrangeAction.MoveEarlier -> layout.move(target.slot, target.slot - 1)
        ArrangeAction.MoveLater -> layout.move(target.slot, target.slot + 1)
        ArrangeAction.Unpin -> (layout.slots.getOrNull(target.slot) as? Slot.App)?.let { layout.unpin(it.key) } ?: layout
        is ArrangeAction.AddToFolder -> layout.addToFolder(target.slot, action.folderSlot)
        is ArrangeAction.NewFolder -> layout.dropOn(target.slot, action.partnerSlot)
        else -> layout
    }
}

/** The test tag of the sheet button for [action]. */
fun ArrangeAction.tag(): String = when (this) {
    ArrangeAction.MoveEarlier -> "btn_move_earlier"
    ArrangeAction.MoveLater -> "btn_move_later"
    ArrangeAction.Unpin -> "btn_unpin"
    ArrangeAction.RenameFolder -> "btn_rename_folder"
    ArrangeAction.RemoveFromFolder -> "btn_remove_from_folder"
    is ArrangeAction.AddToFolder -> "btn_add_to_folder_" + folderSlot
    is ArrangeAction.NewFolder -> "btn_new_folder"
}

/**
 * The words for [action], from the resources. [nameOfSlot] gives the display name of the entry at a slot (an app's label
 * or a folder's name), already wrapped for its own text direction.
 */
fun ArrangeAction.label(strings: Strings, nameOfSlot: (Int) -> String): String = when (this) {
    ArrangeAction.MoveEarlier -> strings.text(R.string.arrange_move_earlier)
    ArrangeAction.MoveLater -> strings.text(R.string.arrange_move_later)
    ArrangeAction.Unpin -> strings.text(R.string.arrange_unpin)
    ArrangeAction.RenameFolder -> strings.text(R.string.arrange_rename_folder)
    ArrangeAction.RemoveFromFolder -> strings.text(R.string.arrange_remove_from_folder)
    is ArrangeAction.AddToFolder -> strings.text(R.string.arrange_add_to_folder, nameOfSlot(folderSlot))
    is ArrangeAction.NewFolder -> strings.text(R.string.arrange_new_folder, nameOfSlot(partnerSlot))
}
