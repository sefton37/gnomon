package ai.talkingrock.gnomon

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.core.text.BidiFormatter
import kotlin.math.floor

/**
 * The page that sits beside home. Pinned is page 1, after home (page 0): it is on the end side, so a finger swipe toward
 * the start brings it up (left in a left-to-right language) and the opposite swipe returns to home. The pager mirrors
 * by itself in a right-to-left language, so there the page is on the left and the reveal swipe is to the right, which
 * is where Android launchers put the next page.
 */
const val HOME_PAGE = 0
const val PINNED_PAGE = 1

/** The direction a finger travels across the screen. */
enum class FingerSide { LEFT, RIGHT }

/** The way a finger moves to bring up the pinned page from home: toward the start of reading, so left in LTR. */
fun revealSwipe(direction: LayoutDirection): FingerSide = if (direction == LayoutDirection.Rtl) FingerSide.RIGHT else FingerSide.LEFT

/** The way a finger moves to return to home from the pinned page: the opposite of [revealSwipe]. */
fun returnSwipe(direction: LayoutDirection): FingerSide = if (revealSwipe(direction) == FingerSide.LEFT) FingerSide.RIGHT else FingerSide.LEFT

/** The size rules of the pinned grid, as pure functions of the window width so they are tested without a device. */
object GridSize {
    const val MIN_COLUMNS = 3
    const val MAX_COLUMNS = 6
    const val CELL_MIN_WIDTH_DP = 72f
    const val CELL_MIN_HEIGHT_DP = 88f
    const val GAP_DP = 4f
    const val SIDE_PADDING_DP = 12f

    /** Columns that fit the width: 84 dp a column, clamped to 3 to 6. */
    fun columns(widthDp: Float): Int = floor((widthDp - 2 * SIDE_PADDING_DP) / 84f).toInt().coerceIn(MIN_COLUMNS, MAX_COLUMNS)

    /** The page holds this many entries whatever the window size; a short window scrolls, it never grows the page. */
    fun capacity(): Int = LayoutLimits.MAX_SLOTS

    /** The width of one cell in dp for a window of [widthDp]. */
    fun cellWidthDp(widthDp: Float): Float {
        val cols = columns(widthDp)
        return (widthDp - 2 * SIDE_PADDING_DP - GAP_DP * (cols - 1)) / cols
    }
}

/** The pager state: it starts on home, and it is remembered only in memory so a fresh start is always on home. */
@Composable
fun rememberHomePagerState(): PagerState = remember { PagerState(currentPage = HOME_PAGE) { 2 } }

/**
 * Home and the pinned page side by side. The pinned page is not composed at start, so home's first frame never waits for
 * the layout or an icon. Once it has been shown it stays composed: with the pinned page after home, taking it out again
 * left the accessibility tree empty for tens of seconds in the emulator, which would leave a TalkBack user with nothing
 * to read after the Home button. An off-screen page in the pager adds nothing to that tree.
 */
@Composable
fun HomePager(state: PagerState, home: @Composable () -> Unit, pinned: @Composable () -> Unit) {
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(state.currentPage) { if (state.currentPage == PINNED_PAGE) shown = true }
    HorizontalPager(state = state, modifier = Modifier.fillMaxSize(), beyondViewportPageCount = if (shown) 1 else 0) { page ->
        if (page == HOME_PAGE) home() else pinned()
    }
}

private fun slotName(slot: Slot, byKey: Map<String, AppEntry>, defaultFolder: String, bidi: BidiFormatter): String = when (slot) {
    is Slot.App -> bidi.unicodeWrap(byKey[slot.key]?.label ?: packageOfKey(slot.key).substringAfterLast('.'))
    is Slot.Folder -> bidi.unicodeWrap(slot.name.ifBlank { defaultFolder })
}

/**
 * The pinned page: a grid that ends, in the person's own order. Long press a cell to drag it (onto another app to make a
 * folder, between cells to reorder); release without moving and the arrange sheet opens with the same actions as buttons,
 * which TalkBack also lists as custom actions. Nothing is only reachable by dragging.
 */
@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
fun PinnedPage(
    apps: List<AppEntry>,
    layout: HomeLayout,
    onLayoutChange: (HomeLayout) -> Unit,
    onLaunch: (AppEntry) -> Unit,
    onOpenDrawer: () -> Unit,
    onOpenHome: () -> Unit,
    minuteOfDay: Int,
) {
    val strings = rememberStrings()
    val bidi = BidiFormatter.getInstance(currentLocale())
    val byKey = remember(apps) { apps.associateBy { it.componentKey() } }
    val defaultFolder = strings.text(R.string.folder_default_name)
    val currentLayout by rememberUpdatedState(layout)
    val change by rememberUpdatedState(onLayoutChange)
    var sheet by remember { mutableStateOf<ArrangeTarget?>(null) }
    var openFolder by remember { mutableStateOf<Int?>(null) }
    var dragIndex by remember { mutableStateOf<Int?>(null) }
    var dragOffset by remember { mutableStateOf(Offset.Zero) }
    val rects = remember { mutableStateMapOf<Int, Rect>() }
    val slop = LocalViewConfiguration.current.touchSlop

    // Back closes the sheet first, then the open folder, and only then (in MainActivity) leaves the page.
    BackHandler(enabled = sheet != null || openFolder != null) { if (sheet != null) sheet = null else openFolder = null }

    fun nameAt(i: Int): String = layout.slots.getOrNull(i)?.let { slotName(it, byKey, defaultFolder, bidi) } ?: ""

    /** Applies a change and opens the name field of a folder the change just made for [madeFolderFor]. */
    fun commit(next: HomeLayout, madeFolderFor: String? = null) {
        val before = currentLayout
        change(next)
        if (madeFolderFor != null) {
            val at = next.slots.indexOfFirst { it is Slot.Folder && madeFolderFor in it.keys }
            val wasInFolder = before.slots.any { it is Slot.Folder && madeFolderFor in it.keys }
            if (at >= 0 && !wasInFolder) openFolder = at
        }
    }

    fun finishDrag() {
        val from = dragIndex ?: return
        val moved = dragOffset.getDistance()
        val start = rects[from]
        val offset = dragOffset
        dragIndex = null
        dragOffset = Offset.Zero
        val lay = currentLayout
        if (start == null || from !in lay.slots.indices) return
        if (moved < slop) {
            sheet = ArrangeTarget.OnPage(from)
            return
        }
        val at = start.center + offset
        val hit = rects.entries.firstOrNull { it.key != from && it.key in lay.slots.indices && it.value.contains(at) } ?: return
        val box = hit.value
        val inner = Rect(box.center - Offset(box.width / 4f, box.height / 4f), Size(box.width / 2f, box.height / 2f))
        val dragged = lay.slots[from]
        if (dragged is Slot.App && inner.contains(at)) {
            commit(lay.dropOn(from, hit.key), dragged.key)
        } else {
            commit(lay.move(from, hit.key))
        }
    }

    Box(Modifier.fillMaxSize().testTag("pinned_page")) {
        // The same ground as home, so a swipe lands on a fresh page of the same home.
        HomeBackdrop(minuteOfDay)
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val columns = GridSize.columns(maxWidth.value)
            Column(
                Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .padding(horizontal = GridSize.SIDE_PADDING_DP.dp)
                    .padding(top = 8.dp, bottom = 10.dp),
                verticalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                PixelText(strings.text(R.string.pinned_title), 3.dp, Color(Theme.SUN))
                Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(GridSize.GAP_DP.dp)) {
                    val shown = layout.slots.withIndex().filter { (_, s) -> s !is Slot.App || byKey.containsKey(s.key) }
                    if (shown.isEmpty()) {
                        BasicText(strings.text(R.string.pinned_empty), style = body(Theme.DIM, 12f), modifier = Modifier.testTag("pinned_empty"))
                    }
                    for (row in shown.chunked(columns)) {
                        Row(
                            Modifier.fillMaxWidth().zIndex(if (row.any { it.index == dragIndex }) 1f else 0f),
                            horizontalArrangement = Arrangement.spacedBy(GridSize.GAP_DP.dp),
                        ) {
                            for ((index, slot) in row) {
                                val name = slotName(slot, byKey, defaultFolder, bidi)
                                val target = ArrangeTarget.OnPage(index)
                                val acts = arrangeActions(layout, target)
                                PinnedCell(
                                    index = index,
                                    name = name,
                                    description = when (slot) {
                                        is Slot.App -> name
                                        is Slot.Folder -> strings.count(R.plurals.folder_description, slot.keys.size, name, slot.keys.size)
                                    },
                                    tag = if (slot is Slot.Folder) "folder_cell" else "pinned_cell",
                                    dragOffset = if (dragIndex == index) dragOffset else null,
                                    actions = acts.map { a ->
                                        a.label(strings, ::nameAt) to {
                                            if (a == ArrangeAction.RenameFolder) openFolder = index else commit(applyArrange(layout, target, a))
                                        }
                                    },
                                    arrangeLabel = strings.text(R.string.arrange_title, name),
                                    onTap = {
                                        when (slot) {
                                            is Slot.App -> byKey[slot.key]?.let(onLaunch)
                                            is Slot.Folder -> openFolder = index
                                        }
                                    },
                                    onArrange = { sheet = target },
                                    onDragStart = { dragIndex = index; dragOffset = Offset.Zero },
                                    onDrag = { dragOffset += it },
                                    onDragEnd = ::finishDrag,
                                    onPlaced = { rects[index] = it },
                                    modifier = Modifier.weight(1f),
                                ) {
                                    when (slot) {
                                        is Slot.App -> byKey[slot.key]?.let { AppIcon(it, 48.dp) }
                                        is Slot.Folder -> FolderTile(slot, byKey)
                                    }
                                }
                            }
                            // A short last row keeps its cells the same width as the rows above it.
                            repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                        }
                    }
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    PromptBar(strings, onOpenDrawer, Modifier.weight(1f))
                    PixelButton(
                        strings.text(R.string.button_home), "btn_open_home", onOpenHome, quiet = true,
                        description = strings.text(R.string.home_open_description),
                    )
                }
            }
        }

        val folderSlot = openFolder
        val folder = folderSlot?.let { layout.slots.getOrNull(it) as? Slot.Folder }
        if (folderSlot != null && folder != null) {
            FolderPane(
                folderSlot = folderSlot,
                folder = folder,
                byKey = byKey,
                bidi = bidi,
                defaultName = defaultFolder,
                onRename = { change(currentLayout.rename(folderSlot, it)) },
                onLaunch = onLaunch,
                onArrange = { member -> sheet = ArrangeTarget.InFolder(folderSlot, member) },
                onClose = { openFolder = null },
            )
        }

        sheet?.let { target ->
            val acts = arrangeActions(layout, target)
            val title = when (target) {
                is ArrangeTarget.OnPage -> nameAt(target.slot)
                is ArrangeTarget.InFolder -> bidi.unicodeWrap(byKey[target.key]?.label ?: "")
            }
            if (acts.isEmpty()) sheet = null
            ArrangeSheet(
                title = strings.text(R.string.arrange_title, title),
                actions = acts.map { a -> a to a.label(strings, ::nameAt) },
                onAction = { a ->
                    if (a == ArrangeAction.RenameFolder && target is ArrangeTarget.OnPage) {
                        openFolder = target.slot
                        sheet = null
                    } else {
                        val here = (target as? ArrangeTarget.OnPage)?.let { layout.slots.getOrNull(it.slot) } as? Slot.App
                        val joins = a is ArrangeAction.NewFolder || a is ArrangeAction.AddToFolder
                        commit(applyArrange(layout, target, a), if (joins) here?.key else null)
                        // Moving keeps the sheet open on the same entry, so repeated moves need no second long press.
                        sheet = when {
                            target is ArrangeTarget.OnPage && a == ArrangeAction.MoveEarlier -> ArrangeTarget.OnPage(target.slot - 1)
                            target is ArrangeTarget.OnPage && a == ArrangeAction.MoveLater -> ArrangeTarget.OnPage(target.slot + 1)
                            else -> null
                        }
                    }
                },
                onClose = { sheet = null },
            )
        }
    }
}

/** One cell of the grid: the tile, the name under it, tap, long press, drag, and the same actions for a screen reader. */
@Composable
private fun PinnedCell(
    index: Int,
    name: String,
    description: String,
    tag: String,
    dragOffset: Offset?,
    actions: List<Pair<String, () -> Unit>>,
    arrangeLabel: String,
    onTap: () -> Unit,
    onArrange: () -> Unit,
    onDragStart: () -> Unit,
    onDrag: (Offset) -> Unit,
    onDragEnd: () -> Unit,
    onPlaced: (Rect) -> Unit,
    modifier: Modifier,
    tile: @Composable () -> Unit,
) {
    val tap by rememberUpdatedState(onTap)
    val start by rememberUpdatedState(onDragStart)
    val drag by rememberUpdatedState(onDrag)
    val end by rememberUpdatedState(onDragEnd)
    val arrange by rememberUpdatedState(onArrange)
    val placed by rememberUpdatedState(onPlaced)
    // Set when a long press starts a drag, so the release that follows is not also read as a tap.
    var heldDown by remember { mutableStateOf(false) }
    Column(
        modifier
            .heightIn(min = GridSize.CELL_MIN_HEIGHT_DP.dp)
            .widthIn(min = GridSize.CELL_MIN_WIDTH_DP.dp)
            .onGloballyPositioned { placed(Rect(it.positionInRoot(), Size(it.size.width.toFloat(), it.size.height.toFloat()))) }
            .graphicsLayer {
                translationX = dragOffset?.x ?: 0f
                translationY = dragOffset?.y ?: 0f
                alpha = if (dragOffset != null) 0.85f else 1f
            }
            .testTag(tag)
            .pointerInput(index) {
                detectTapGestures(
                    onPress = { heldDown = false },
                    onTap = { if (!heldDown) tap() else heldDown = false },
                )
            }
            .pointerInput(index) {
                detectDragGesturesAfterLongPress(
                    onDragStart = { heldDown = true; start() },
                    onDrag = { change, amount -> change.consume(); drag(amount) },
                    onDragEnd = { end() },
                    onDragCancel = { end() },
                )
            }
            .clearAndSetSemantics {
                contentDescription = description
                role = Role.Button
                onClick { tap(); true }
                onLongClick(label = arrangeLabel) { arrange(); true }
                customActions = actions.map { (label, run) -> CustomAccessibilityAction(label) { run(); true } }
            }
            .padding(vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        tile()
        BasicText(
            name,
            style = TextStyle(color = Color(Theme.FG), fontSize = 11.sp, fontFamily = FontFamily.Monospace, textAlign = TextAlign.Center),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            // Over the sky the label needs the same panel ground the home panes have, or a moon or star can sit under it.
            modifier = Modifier.background(Color(Theme.BG).copy(alpha = Theme.current.chrome.panelAlpha)).padding(horizontal = 3.dp),
        )
    }
}

/** A folder's tile: the era border with up to four of its apps' icons in two rows. */
@Composable
private fun FolderTile(folder: Slot.Folder, byKey: Map<String, AppEntry>) {
    val minis = folder.keys.mapNotNull { byKey[it] }.take(4)
    Column(
        Modifier
            .size(48.dp)
            .background(Color(Theme.PANEL))
            .eraBorder(Color(Theme.SUN))
            .padding(3.dp),
        verticalArrangement = Arrangement.SpaceEvenly,
    ) {
        for (pair in minis.chunked(2)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                for (app in pair) AppIcon(app, 17.dp)
            }
        }
    }
}

/** The open folder: its name field and its apps. Closing it, or removing the apps down to one, returns to the page. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FolderPane(
    folderSlot: Int,
    folder: Slot.Folder,
    byKey: Map<String, AppEntry>,
    bidi: BidiFormatter,
    defaultName: String,
    onRename: (String) -> Unit,
    onLaunch: (AppEntry) -> Unit,
    onArrange: (String) -> Unit,
    onClose: () -> Unit,
) {
    val strings = rememberStrings()
    // The field keeps what the person typed (a trailing space included); the layout keeps the trimmed, normalised name.
    var typed by remember(folderSlot) { mutableStateOf(folder.name) }
    Box(
        Modifier
            .fillMaxSize()
            .background(Color(Theme.BG).copy(alpha = 0.92f))
            .pointerInput(Unit) { detectTapGestures(onTap = { onClose() }) },
        contentAlignment = Alignment.Center,
    ) {
        Pane(
            bidi.unicodeWrap(folder.name.ifBlank { defaultName }),
            modifier = Modifier.fillMaxWidth().padding(20.dp).testTag("folder_pane").pointerInput(Unit) { detectTapGestures { } },
        ) {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .background(Color(Theme.PANEL))
                        .eraBorder(Color(Theme.RULE))
                        .padding(horizontal = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    BasicTextField(
                        value = typed,
                        onValueChange = {
                            typed = HomeLayout.limitNameInput(it)
                            onRename(typed)
                        },
                        singleLine = true,
                        textStyle = TextStyle(color = Color(Theme.FG), fontSize = 14.sp, fontFamily = FontFamily.Monospace),
                        cursorBrush = SolidColor(Color(Theme.SUN)),
                        // The field itself is the tap target, so it is the 48 dp box, with the text in its middle.
                        decorationBox = { inner -> Box(Modifier.heightIn(min = 48.dp), contentAlignment = Alignment.CenterStart) { inner() } },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("folder_name_field")
                            .clearAndSetSemantics { contentDescription = strings.text(R.string.folder_name_description) },
                    )
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (member in folder.keys) {
                        val app = byKey[member] ?: continue
                        val label = bidi.unicodeWrap(app.label)
                        Column(
                            Modifier
                                .widthIn(min = GridSize.CELL_MIN_WIDTH_DP.dp)
                                .heightIn(min = GridSize.CELL_MIN_HEIGHT_DP.dp)
                                .testTag("folder_member")
                                .pointerInput(member) {
                                    detectTapGestures(onLongPress = { onArrange(member) }, onTap = { onLaunch(app) })
                                }
                                .clearAndSetSemantics {
                                    contentDescription = label
                                    role = Role.Button
                                    onClick { onLaunch(app); true }
                                    onLongClick(label = strings.text(R.string.arrange_title, label)) { onArrange(member); true }
                                }
                                .padding(vertical = 4.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            AppIcon(app, 48.dp)
                            BasicText(
                                label,
                                style = TextStyle(color = Color(Theme.FG), fontSize = 11.sp, fontFamily = FontFamily.Monospace, textAlign = TextAlign.Center),
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
                PixelButton(strings.text(R.string.button_close_folder), "btn_close_folder", onClose, quiet = true)
            }
        }
    }
}

/** The arrange sheet: every action as a button, so arranging never needs a drag. */
@Composable
private fun ArrangeSheet(
    title: String,
    actions: List<Pair<ArrangeAction, String>>,
    onAction: (ArrangeAction) -> Unit,
    onClose: () -> Unit,
) {
    val strings = rememberStrings()
    Box(
        Modifier
            .fillMaxSize()
            .background(Color(Theme.BG).copy(alpha = 0.92f))
            .pointerInput(Unit) { detectTapGestures(onTap = { onClose() }) },
        contentAlignment = Alignment.Center,
    ) {
        Pane(title, modifier = Modifier.fillMaxWidth().padding(20.dp).testTag("arrange_sheet").pointerInput(Unit) { detectTapGestures { } }) {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                for ((action, label) in actions) PixelButton(label, action.tag(), { onAction(action) })
                PixelButton(strings.text(R.string.arrange_close), "btn_close_sheet", onClose, quiet = true)
            }
        }
    }
}
