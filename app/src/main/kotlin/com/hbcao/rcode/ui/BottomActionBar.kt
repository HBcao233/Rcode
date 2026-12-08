package com.hbcao.rcode.ui

import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.hbcao.rcode.R
import com.hbcao.rcode.icons.KeyboardArrowDown
import com.hbcao.rcode.icons.KeyboardArrowLeft
import com.hbcao.rcode.icons.KeyboardArrowRight
import com.hbcao.rcode.icons.KeyboardArrowUp
import com.hbcao.rcode.icons.KeyboardTab
import com.hbcao.rcode.icons.MoreHoriz
import com.hbcao.rcode.icons.Redo
import com.hbcao.rcode.icons.Save
import com.hbcao.rcode.icons.Search
import com.hbcao.rcode.icons.Undo
import com.hbcao.rcode.state.ActionBarItemId
import com.hbcao.rcode.state.ActionBarState
import com.hbcao.rcode.state.EditHistoryState
import com.hbcao.rcode.state.HardwareModifiersState
import com.hbcao.rcode.ui.theme.ActionBarColors
import com.hbcao.rcode.ui.theme.actionBarColors
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** The height of each of action bar row */
private val ACTION_BAR_ROW_HEIGHT_DP = 36.dp

/** Distance from the icon's top-right corner;. */
private val DIRTY_DOT_OFFSET_DP = 5.dp

/** One bottom-bar button; the list is rebuilt whenever the editor state changes (T-0028). */
data class ActionItem(
    val id: ActionBarItemId,
    val enabled: Boolean = true,
    /** Modifier toggles (Ctrl/Shift) keep the SelectedAction tint while active. */
    val active: Boolean = false,
    /** Save: show the unsaved-changes dot (Q-T28-5). */
    val showDirtyDot: Boolean = false,
    val onClick: () -> Unit,
    val icon: @Composable (Color) -> Unit,
    /**
     * T-0033: action repeated while the button is held (Q-T33-4). Only the four
     * arrows set it; `null` keeps the button a plain tap.
     */
    val onRepeatStep: (() -> Unit)? = null,
)

@Composable
fun BottomActionBar(
    row1Items: List<ActionItem>,
    row2Items: List<ActionItem>,
    modifier: Modifier = Modifier,
) {
    val colors = actionBarColors()
    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surfaceContainerLowest),
        // rgb(255, 255, 255)
    ) {
        ActionBarRow(items = row1Items, colors = colors)
        ActionBarRow(items = row2Items, colors = colors)
    }
}

/** Icon button; [contentDescription] is the TalkBack name and comes from strings.xml. */
fun iconItem(
    id: ActionBarItemId,
    contentDescription: String,
    imageVector: ImageVector,
    onClick: () -> Unit,
    enabled: Boolean = true,
    active: Boolean = false,
    showDirtyDot: Boolean = false,
    onRepeatStep: (() -> Unit)? = null,
): ActionItem =
    ActionItem(
        id = id,
        enabled = enabled,
        active = active,
        showDirtyDot = showDirtyDot,
        onClick = onClick,
        icon = { tint ->
            Icon(
                imageVector = imageVector,
                contentDescription = contentDescription,
                tint = tint,
                modifier = Modifier.size(20.dp),
            )
        },
        onRepeatStep = onRepeatStep,
    )

/** Text button (CTRL, SHFT, brackets); the visible label also names the button. */
fun textItem(
    id: ActionBarItemId,
    label: String,
    contentDescription: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    active: Boolean = false,
    showDirtyDot: Boolean = false,
): ActionItem =
    ActionItem(
        id = id,
        enabled = enabled,
        active = active,
        showDirtyDot = showDirtyDot,
        onClick = onClick,
        icon = { tint ->
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                color = tint,
                modifier = Modifier.semantics { this.contentDescription = contentDescription },
            )
        },
    )

@Composable
fun row1Items(
    state: ActionBarState,
    hardwareModifiers: HardwareModifiersState,
    hardwareAction: ActionBarItemId?,
    history: EditHistoryState,
    dirty: Boolean,
    saveEnabled: Boolean,
    onToggleCtrl: () -> Unit,
    onToggleShift: () -> Unit,
    onOtherButton: () -> Unit,
    onTab: () -> Unit,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    onSave: () -> Unit,
): List<ActionItem> =
    listOf(
        textItem(
            id = ActionBarItemId.Ctrl,
            label = stringResource(R.string.action_bar_ctrl_label),
            contentDescription = stringResource(R.string.action_bar_ctrl),
            active = state.ctrlActive || hardwareModifiers.ctrl,
            onClick = onToggleCtrl,
        ),
        iconItem(
            id = ActionBarItemId.Tab,
            contentDescription = stringResource(R.string.action_bar_tab),
            imageVector = KeyboardTab,
            active = hardwareAction == ActionBarItemId.Tab,
            onClick = {
                onOtherButton()
                onTab()
            },
        ),
        textItem(
            id = ActionBarItemId.Shift,
            label = stringResource(R.string.action_bar_shift_label),
            contentDescription = stringResource(R.string.action_bar_shift),
            active = state.shiftActive || hardwareModifiers.shift,
            onClick = onToggleShift,
        ),
        iconItem(
            id = ActionBarItemId.Undo,
            contentDescription = stringResource(R.string.action_bar_undo),
            imageVector = Undo,
            enabled = history.canUndo,
            onClick = {
                onOtherButton()
                onUndo()
            },
        ),
        iconItem(
            id = ActionBarItemId.Redo,
            contentDescription = stringResource(R.string.action_bar_redo),
            imageVector = Redo,
            enabled = history.canRedo,
            onClick = {
                onOtherButton()
                onRedo()
            },
        ),
        iconItem(
            id = ActionBarItemId.Search,
            contentDescription = stringResource(R.string.action_bar_search),
            imageVector = Search,
            onClick = onOtherButton,
        ),
        iconItem(
            id = ActionBarItemId.Save,
            contentDescription = stringResource(R.string.action_bar_save),
            imageVector = Save,
            enabled = saveEnabled,
            showDirtyDot = dirty,
            onClick = {
                onOtherButton()
                onSave()
            },
        ),
        iconItem(
            id = ActionBarItemId.More,
            contentDescription = stringResource(R.string.action_bar_more),
            imageVector = MoreHoriz,
            onClick = onOtherButton,
        ),
    )

@Composable
fun row2Items(
    hardwareAction: ActionBarItemId?,
    onOtherButton: () -> Unit,
    onMoveHorizontal: (Int) -> Unit,
    onMoveVertical: (Int) -> Unit,
    onInsertText: (String) -> Unit,
): List<ActionItem> {
    val braceOpen = stringResource(R.string.action_bar_brace_open_label)
    val braceClose = stringResource(R.string.action_bar_brace_close_label)
    val bracketOpen = stringResource(R.string.action_bar_bracket_open_label)
    val bracketClose = stringResource(R.string.action_bar_bracket_close_label)
    return listOf(
        iconItem(
            id = ActionBarItemId.MoveLeft,
            contentDescription = stringResource(R.string.action_bar_move_left),
            imageVector = KeyboardArrowLeft,
            active = hardwareAction == ActionBarItemId.MoveLeft,
            onClick = {
                onOtherButton()
                onMoveHorizontal(-1)
            },
            onRepeatStep = {
                onOtherButton()
                onMoveHorizontal(-1)
            },
        ),
        iconItem(
            id = ActionBarItemId.MoveRight,
            contentDescription = stringResource(R.string.action_bar_move_right),
            imageVector = KeyboardArrowRight,
            active = hardwareAction == ActionBarItemId.MoveRight,
            onClick = {
                onOtherButton()
                onMoveHorizontal(1)
            },
            onRepeatStep = {
                onOtherButton()
                onMoveHorizontal(1)
            },
        ),
        iconItem(
            id = ActionBarItemId.MoveUp,
            contentDescription = stringResource(R.string.action_bar_move_up),
            imageVector = KeyboardArrowUp,
            active = hardwareAction == ActionBarItemId.MoveUp,
            onClick = {
                onOtherButton()
                onMoveVertical(-1)
            },
            onRepeatStep = {
                onOtherButton()
                onMoveVertical(-1)
            },
        ),
        iconItem(
            id = ActionBarItemId.MoveDown,
            contentDescription = stringResource(R.string.action_bar_move_down),
            imageVector = KeyboardArrowDown,
            active = hardwareAction == ActionBarItemId.MoveDown,
            onClick = {
                onOtherButton()
                onMoveVertical(1)
            },
            onRepeatStep = {
                onOtherButton()
                onMoveVertical(1)
            },
        ),
        textItem(
            id = ActionBarItemId.BraceOpen,
            label = braceOpen,
            contentDescription = stringResource(R.string.action_bar_brace_open),
            active = hardwareAction == ActionBarItemId.BraceOpen,
            onClick = {
                onOtherButton()
                onInsertText(braceOpen)
            },
        ),
        textItem(
            id = ActionBarItemId.BraceClose,
            label = braceClose,
            contentDescription = stringResource(R.string.action_bar_brace_close),
            active = hardwareAction == ActionBarItemId.BraceClose,
            onClick = {
                onOtherButton()
                onInsertText(braceClose)
            },
        ),
        textItem(
            id = ActionBarItemId.BracketOpen,
            label = bracketOpen,
            contentDescription = stringResource(R.string.action_bar_bracket_open),
            active = hardwareAction == ActionBarItemId.BracketOpen,
            onClick = {
                onOtherButton()
                onInsertText(bracketOpen)
            },
        ),
        textItem(
            id = ActionBarItemId.BracketClose,
            label = bracketClose,
            contentDescription = stringResource(R.string.action_bar_bracket_close),
            active = hardwareAction == ActionBarItemId.BracketClose,
            onClick = {
                onOtherButton()
                onInsertText(bracketClose)
            },
        ),
    )
}

@Composable
private fun ActionBarRow(
    items: List<ActionItem>,
    colors: ActionBarColors,
) {
    LazyRow(
        modifier = Modifier.fillMaxWidth(),
    ) {
        items(items, key = { it.id }) { item ->
            ActionBarButton(
                item = item,
                colors = colors,
                modifier = Modifier.fillParentMaxWidth(1f / 8f).height(ACTION_BAR_ROW_HEIGHT_DP),
            )
        }
    }
}

/**
 * One button: the SelectedAction blue while pressed (every item) or while a modifier
 * toggle is active, the disabled content color when it cannot act (T-0028, B1/E1/V2).
 *
 * The press itself is one `pointerInput` gesture (T-0033, Q-T33-6) instead of
 * `clickable`, because a held arrow has to repeat: the gesture emits
 * [PressInteraction]s manually so the tint still works (T-0032), runs [HoldRepeat]
 * through the four arrows, and exposes `role` + `onClick` semantics so TalkBack and
 * `performClick()` keep working. The press tint is held for
 * [ActionBarFeedback.TINT_AFTER_RELEASE_MILLIS] after the last release (Q-T32-4), so
 * a quick tap does not flash by unseen; the click itself fires on release without
 * extra delay.
 */
@Composable
private fun ActionBarButton(
    item: ActionItem,
    colors: ActionBarColors,
    modifier: Modifier = Modifier,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val momentarilyTinted = rememberPressTint(interactionSource)
    // The rows are rebuilt on every state change; the gesture must keep calling the
    // latest callbacks without restarting mid-press, hence `rememberUpdatedState`
    // instead of `pointerInput` keys.
    val click by rememberUpdatedState(item.onClick)
    val repeatStep by rememberUpdatedState(item.onRepeatStep)
    val tint =
        when {
            !item.enabled -> colors.disabled
            item.active || momentarilyTinted -> colors.selected
            else -> LocalContentColor.current
        }
    Box(
        modifier =
            modifier
                .semantics {
                    role = Role.Button
                    if (item.enabled) {
                        onClick {
                            click()
                            true
                        }
                    } else {
                        disabled()
                    }
                }.pointerInput(item.enabled) {
                    if (!item.enabled) return@pointerInput
                    val touchSlop = viewConfiguration.touchSlop
                    val hold = HoldRepeat()
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val press = PressInteraction.Press(down.position)
                        interactionSource.tryEmit(press)
                        var outcome = HoldOutcome(end = PressEnd.Cancelled, stepped = false)
                        try {
                            outcome = awaitPress(down, hold, touchSlop, repeatStep)
                        } finally {
                            interactionSource.tryEmit(
                                if (outcome.end == PressEnd.Released) {
                                    PressInteraction.Release(press)
                                } else {
                                    PressInteraction.Cancel(press)
                                },
                            )
                        }
                        // Q-T33-5: a hold that already repeated must not click again.
                        if (outcome.end == PressEnd.Released && !outcome.stepped) click()
                    }
                }.testTag(item.id.tag),
        contentAlignment = Alignment.Center,
    ) {
        item.icon(tint)
        if (item.showDirtyDot) {
            // Q-T28-5 (user feedback): the dot sits beside the icon's top-right
            // corner instead of on top of it; it is drawn outside the icon bounds
            // and the button keeps its size.
            Box(
                modifier =
                    Modifier
                        .align(Alignment.TopEnd)
                        .offset(x = -DIRTY_DOT_OFFSET_DP * 2, y = DIRTY_DOT_OFFSET_DP)
                        .size(DIRTY_DOT_SIZE_DP)
                        .testTag(DIRTY_DOT_TAG)
                        .background(colors.dirtyDot, CircleShape),
            )
        }
    }
}

/**
 * `true` while a button should be tinted: during the press and for the rest of the
 * window after the last release (Q-T32-4).
 *
 * The raw interaction stream is collected instead of `collectIsPressedAsState()`:
 * a quick tap delivers Press and Release before the next frame, so the derived
 * `pressed` state may never be `true` in composition and the tint would be lost.
 * Every release restarts the window, so a rapid second tap extends it.
 */
@Composable
private fun rememberPressTint(interactionSource: InteractionSource): Boolean {
    var tinted by remember { mutableStateOf(false) }
    LaunchedEffect(interactionSource) {
        val tint = PressTint()
        var clearJob: Job? = null
        interactionSource.interactions.collect { interaction ->
            when (interaction) {
                is PressInteraction.Press -> {
                    clearJob?.cancel()
                    tint.onPress(SystemClock.elapsedRealtime())
                    tinted = true
                }

                is PressInteraction.Release,
                is PressInteraction.Cancel,
                -> {
                    clearJob?.cancel()
                    val releasedAtMillis = SystemClock.elapsedRealtime()
                    tint.onRelease(releasedAtMillis)
                    clearJob =
                        launch {
                            val remaining = tint.remainingMillis(releasedAtMillis)
                            if (remaining > 0) delay(remaining)
                            tinted = false
                        }
                }
            }
        }
    }
    return tinted
}

/**
 * One bottom-bar press: a tap clicks on release; a held arrow repeats every
 * [HoldRepeat.delayForStep] until the pointer is released or cancelled (T-0033).
 *
 * The waits use [AwaitPointerEventScope.withTimeoutOrNull], the timeout that is
 * allowed inside Compose's restricted pointer coroutine. [onStep] is `null` for
 * buttons that must not repeat: a long press on them still clicks on release.
 */
private suspend fun AwaitPointerEventScope.awaitPress(
    down: PointerInputChange,
    hold: HoldRepeat,
    touchSlop: Float,
    onStep: (() -> Unit)?,
): HoldOutcome {
    var end: PressEnd? = null
    var step = 0
    var stepped = false
    while (end == null) {
        end =
            withTimeoutOrNull(hold.delayForStep(step)) {
                awaitPressEnd(down.id, down.position, touchSlop)
            }
        if (end == null) {
            step += 1
            if (onStep != null) {
                onStep()
                stepped = true
            }
        }
    }
    return HoldOutcome(end = end, stepped = stepped)
}

/**
 * Waits until [pointerId] is released ([PressEnd.Released]) or the press is cancelled
 * ([PressEnd.Cancelled]). A move beyond [touchSlop] from the down position is a
 * cancel: that is how a held arrow stops when the finger slides off the button, and
 * how an unconsumed down lets the parent `LazyRow` take over the drag (T-0033).
 */
private suspend fun AwaitPointerEventScope.awaitPressEnd(
    pointerId: PointerId,
    downPosition: Offset,
    touchSlop: Float,
): PressEnd {
    while (true) {
        val event = awaitPointerEvent()
        val change = event.changes.firstOrNull { it.id == pointerId } ?: return PressEnd.Cancelled
        if (!change.pressed) return PressEnd.Released
        if (change.isConsumed) return PressEnd.Cancelled
        if ((change.position - downPosition).getDistance() > touchSlop) return PressEnd.Cancelled
    }
}
