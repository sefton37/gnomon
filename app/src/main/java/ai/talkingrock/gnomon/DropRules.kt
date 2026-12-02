package ai.talkingrock.gnomon

/**
 * What a drop on the pinned grid does, as pure functions so it is tested without a device. The page decides which cell
 * the finger is over and whether it has paused there; everything else follows from these rules.
 */
object DropRules {
    /** How long an app is held over another entry before letting go makes a folder. The ring shows when it has passed. */
    const val FOLDER_DWELL_MS = 450L
}

/**
 * The layout after the app or folder in cell [from] is let go over cell [to] (null when the finger is off the grid).
 * [dwelled] is true when the pause passed over an app or a folder, so the ring was showing.
 *
 * An empty cell takes the entry. An occupied cell and the dragged entry exchange places, unless the entry is an app that
 * paused: then it joins or makes a folder (a full folder refuses and nothing changes). A folder is never put inside
 * anything, so a folder always exchanges places. Off the grid, or on its own cell, nothing changes.
 */
fun resolveDrop(layout: HomeLayout, from: Int, to: Int?, dwelled: Boolean): HomeLayout {
    if (to == null || !GridCells.valid(to) || from == to) return layout
    val dragged = layout.at(from) ?: return layout
    if (layout.at(to) == null) return layout.move(from, to)
    return if (dwelled && dragged is Slot.App) layout.dropOn(from, to) else layout.move(from, to)
}

/**
 * The cell under a point, for a grid [width] wide whose rows are [rowHeight] tall; [x] and [y] are measured from the
 * grid's own top corner. Null outside the grid. In a right-to-left layout cell 0 is at the right, so columns mirror.
 */
fun cellAt(x: Float, y: Float, width: Float, rowHeight: Float, rtl: Boolean): Int? {
    if (width <= 0f || rowHeight <= 0f || x < 0f || y < 0f || x >= width) return null
    val row = (y / rowHeight).toInt()
    if (row >= GridCells.ROWS) return null
    val col = (x / (width / GridCells.COLUMNS)).toInt().coerceAtMost(GridCells.COLUMNS - 1)
    return row * GridCells.COLUMNS + if (rtl) GridCells.COLUMNS - 1 - col else col
}
