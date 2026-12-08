package com.hbcao.rcode.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hbcao.rcode.R
import com.hbcao.rcode.icons.Add
import com.hbcao.rcode.icons.Close
import com.hbcao.rcode.state.session.TabUiState

/** Fixed height of the tab strip; the editor never sits behind it (Q-T38-1). */
val TAB_STRIP_HEIGHT: Dp = 44.dp

/** testTag of the whole strip, for Compose UI tests. */
const val TAB_STRIP_TAG: String = "tab_strip"

/** testTag of the trailing "+" button. */
const val TAB_NEW_TAG: String = "tab_new"

/** testTag of one tab: `tab_<tabId>`. */
fun tabTag(tabId: Long): String = "tab_$tabId"

/** testTag of a tab's close button: `tab_close_<tabId>`. */
fun tabCloseTag(tabId: Long): String = "tab_close_$tabId"

/** testTag of a tab's dirty dot: `tab_dirty_<tabId>`. */
fun tabDirtyTag(tabId: Long): String = "tab_dirty_$tabId"

/** testTag of the "manage tabs" list inside the 200 MiB sheet. */
const val TABS_MANAGE_LIST_TAG: String = "tabs_manage_list"

/** testTag of one row of the "manage tabs" list: `manage_tab_<tabId>`. */
fun manageTabTag(tabId: Long): String = "manage_tab_$tabId"

/** testTag of a row's close button in the "manage tabs" list: `manage_close_<tabId>`. */
fun manageCloseTag(tabId: Long): String = "manage_close_$tabId"

/**
 * Horizontal tab bar below the `TopAppBar` (T-0038, ADR-0005 §2).
 *
 * Every tab is always visible by scrolling: names are elided, never hidden behind an
 * overflow menu (ADR-0005 §6). The active tab is tinted and gets an indicator line; a
 * 6 dp dot marks unsaved edits; the close button is always shown with a 44 dp touch
 * target. The trailing "+" creates and activates a new untitled tab.
 *
 * @param tabs ordered snapshots; only metadata, no document text.
 * @param activeTabId tab to highlight; the strip scrolls it into view.
 * @param enabled `false` while a close dialog or a save owns the tabs (Q-T38-6).
 */
@Composable
fun TabStrip(
    tabs: List<TabUiState>,
    activeTabId: Long,
    enabled: Boolean,
    onSelect: (Long) -> Unit,
    onClose: (Long) -> Unit,
    onNewTab: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val listState = rememberLazyListState()
    // Keep the active tab reachable when switching from the "manage tabs" sheet: no
    // animation on the tab content itself, only the scroll is animated.
    LaunchedEffect(activeTabId, tabs.size) {
        val index = tabs.indexOfFirst { it.tabId == activeTabId }
        if (index >= 0) listState.animateScrollToItem(index)
    }
    val stripDescription = stringResource(R.string.tabs_strip_description)
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        contentColor = MaterialTheme.colorScheme.onSurface,
        modifier =
            modifier
                .fillMaxWidth()
                .height(TAB_STRIP_HEIGHT)
                .testTag(TAB_STRIP_TAG),
    ) {
        Row(
            modifier = Modifier.fillMaxSize(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            LazyRow(
                state = listState,
                modifier =
                    Modifier
                        .weight(1f)
                        .semantics { contentDescription = stripDescription },
                contentPadding = PaddingValues(horizontal = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                items(tabs, key = { it.tabId }) { tab ->
                    TabItem(
                        tab = tab,
                        active = tab.tabId == activeTabId,
                        enabled = enabled,
                        onSelect = onSelect,
                        onClose = onClose,
                    )
                }
            }
            IconButton(
                onClick = onNewTab,
                enabled = enabled,
                modifier =
                    Modifier
                        .padding(end = 4.dp)
                        .size(44.dp)
                        .testTag(TAB_NEW_TAG),
            ) {
                Icon(
                    imageVector = Add,
                    contentDescription = stringResource(R.string.tabs_new),
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

/** One tab: dirty dot, elided name, close button and the active indicator. */
@Composable
private fun TabItem(
    tab: TabUiState,
    active: Boolean,
    enabled: Boolean,
    onSelect: (Long) -> Unit,
    onClose: (Long) -> Unit,
) {
    val switchLabel = stringResource(R.string.tabs_switch_to, tab.displayName)
    val closeLabel = stringResource(R.string.tabs_close, tab.displayName)
    val container = if (active) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent
    Column(
        modifier =
            Modifier
                .height(TAB_STRIP_HEIGHT)
                .widthIn(min = TAB_MIN_WIDTH, max = TAB_MAX_WIDTH)
                .clip(RoundedCornerShape(topStart = TAB_CORNER, topEnd = TAB_CORNER))
                .background(container)
                .clickable(enabled = enabled) { onSelect(tab.tabId) }
                .testTag(tabTag(tab.tabId))
                .semantics {
                    selected = active
                    contentDescription = switchLabel
                },
    ) {
        Row(
            modifier =
                Modifier
                    .weight(1f)
                    .fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (tab.dirty) {
                Box(
                    modifier =
                        Modifier
                            .padding(start = 8.dp)
                            .size(TAB_DIRTY_DOT_SIZE)
                            .testTag(tabDirtyTag(tab.tabId))
                            .background(MaterialTheme.colorScheme.primary, CircleShape),
                )
            }
            Text(
                text = tab.displayName,
                style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier =
                    Modifier
                        .weight(1f, fill = false)
                        .padding(start = 6.dp, end = 2.dp),
            )
            IconButton(
                onClick = { onClose(tab.tabId) },
                enabled = enabled,
                modifier =
                    Modifier
                        .size(TAB_CLOSE_TOUCH)
                        .testTag(tabCloseTag(tab.tabId)),
            ) {
                Icon(
                    imageVector = Close,
                    contentDescription = closeLabel,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
        // Indicator bar under the active tab: colour alone is not enough on a grey strip.
        Box(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .height(TAB_INDICATOR_HEIGHT)
                    .background(if (active) MaterialTheme.colorScheme.primary else Color.Transparent),
        )
    }
}

/** Q-T38-3: the strip scrolls, so a tab is wide enough to read but never dominant. */
private val TAB_MIN_WIDTH = 96.dp
private val TAB_MAX_WIDTH = 220.dp

/** Q-T38-3: close button touch target; also the row height. */
private val TAB_CLOSE_TOUCH = 44.dp

/** Q-T38-3: dirty dot diameter. */
private val TAB_DIRTY_DOT_SIZE = 6.dp

private val TAB_CORNER = 6.dp

/** Height of the active-tab indicator line. */
private val TAB_INDICATOR_HEIGHT = 2.dp
