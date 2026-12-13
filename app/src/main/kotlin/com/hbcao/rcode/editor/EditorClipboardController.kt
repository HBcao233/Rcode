package com.hbcao.rcode.editor

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.util.Log
import android.widget.Toast
import com.hbcao.rcode.R

/**
 * Clipboard and floating Copy/Cut/Paste menu of one editor view (T-0081, `backlog.md` §4.8).
 *
 * This is the single entry of the clipboard and of the [SelectionMenu]: the copy, cut and
 * paste actions of the menu, the button/IME/hardware shortcuts, the right-click context
 * menu and the scroll-driven hide/reopen all end here. [showSelectionMenu] places the menu
 * over the selection block, [showContextMenuAt] places it at a pointer, and
 * [hideSelectionMenuForScroll] / [showPendingSelectionMenu] hide it while the content
 * moves and reopen it once it stopped.
 *
 * **Units**
 * - `pointX` / `pointY` of [showContextMenuAt] are **screen** coordinates: raw device
 *   pixels with neither the scroll offsets nor the padding subtracted.
 * - The `anchor*` / `x` / `y` of the [SelectionMenuGeometry] placements are **view**
 *   coordinates (scroll and padding already applied); `margin` is
 *   `MENU_MARGIN_DP * host.density`.
 * - Byte offsets are UTF-8; the length of the string [copySelection] hands to the
 *   clipboard is UTF-16 code units.
 *
 * **Threading**
 * Main thread only, like every collaborator of [EditorViewHost]. `ClipboardManager` is a
 * synchronous Binder call and [Toast] / [PopupWindow]-backed [SelectionMenu] are main
 * thread only as well. The FFI is reached only through [EditorViewHost.session]
 * (`selection`, `selectedText`, `deleteRange`, `insertText`) and through
 * [EditorSelectionController.notifySelectionChanged] / [EditorScrollController.refreshViewport],
 * all synchronously. No background thread is created or read here.
 *
 * **State ownership**
 * [EditorPaintState], [EditorLayoutState] and [EditorSelectionInteractionState] are
 * created by the view and injected here, as are the three controllers and the
 * [SelectionMenu]. The controller writes `selectionMenuPending` and, at the start of
 * [copySelection], `selection`; it only reads `selectionRows`, `layout.scrollX` /
 * `scrollY`, `layout.visibleRows` and `paint.handleGap` / `paint.handleHalfSize`. It never
 * creates or replaces a holder, never caches [EditorViewHost.session], and never creates or
 * dismisses the injected [SelectionMenu] beyond `show` / `dismiss`.
 *
 * **Boundaries**
 * This file must not import the Android view class, must not mention Android pointer
 * events and must not refer to the editor view class. Platform capabilities arrive only
 * through
 * [EditorViewHost] ([viewContext], [widthPx] / [heightPx], [paddingTopPx] /
 * [paddingBottomPx], [density], [attachedToWindow]) and through the injected
 * [SelectionMenu], which owns the `View` anchor (T-0081 Q-T81-1). The only side effects
 * outside this class are the popup show/hide, the clipboard read/write, [Toast], [Log.w]
 * and the two collaborator calls.
 */
internal class EditorClipboardController(
    private val host: EditorViewHost,
    private val paint: EditorPaintState,
    private val layout: EditorLayoutState,
    private val selection: EditorSelectionInteractionState,
    private val geometry: EditorLayoutController,
    private val scroll: EditorScrollController,
    private val selectionController: EditorSelectionController,
    private val menu: SelectionMenu,
) {
    fun dismissSelectionMenu() {
        selection.selectionMenuPending = false
        menu.dismiss()
    }

    /**
     * Hides the menu while the finger or a fling moves the content (T-0031).
     *
     * Showing it again on every dragged frame made it chase the text, so a scroll only
     * records that the menu is pending; [showPendingSelectionMenu] reopens it when the
     * drag ends or the fling settles.
     */
    fun hideSelectionMenuForScroll() {
        selection.selectionMenuPending = !selection.selection.isEmpty
        menu.dismiss()
    }

    /** Reopens the menu after a scroll, when a selection is still around. */
    fun showPendingSelectionMenu() {
        if (!selection.selectionMenuPending) return
        selection.selectionMenuPending = false
        showSelectionMenu()
    }

    /**
     * Shows Copy/Cut/Paste above the selection, or below when there is no room.
     *
     * The menu only exists for a non-empty selection (Q-T31-4); Paste is disabled
     * when the clipboard holds no plain text.
     */
    fun showSelectionMenu() {
        if (selection.selection.isEmpty || host.widthPx <= 0 || host.heightPx <= 0 || !host.attachedToWindow) {
            dismissSelectionMenu()
            return
        }
        val topRow = geometry.firstVisibleRow()
        val bottomRowExclusive = topRow + layout.visibleRows
        var left = Float.MAX_VALUE
        var right = -Float.MAX_VALUE
        var top = Float.MAX_VALUE
        var bottom = -Float.MAX_VALUE
        for (row in selection.selectionRows) {
            if (row.lineIndex < topRow || row.lineIndex >= bottomRowExclusive) continue
            left = minOf(left, row.left)
            right = maxOf(right, row.right)
            top = minOf(top, row.top)
            bottom = maxOf(bottom, row.bottom)
        }
        if (left > right || top > bottom) {
            dismissSelectionMenu()
            return
        }
        val pasteEnabled = clipboardPlainText() != null
        menu.show(pasteEnabled = pasteEnabled) { menuWidth, menuHeight ->
            val w = host.widthPx.toFloat()
            SelectionMenuGeometry.placement(
                anchorLeft = (left - layout.scrollX).coerceIn(0f, w),
                anchorRight = (right - layout.scrollX).coerceIn(0f, w),
                anchorTop = top - layout.scrollY,
                anchorBottom = bottom - layout.scrollY,
                menuWidth = menuWidth,
                menuHeight = menuHeight,
                viewWidth = host.widthPx,
                viewHeight = host.heightPx,
                paddingTop = host.paddingTopPx,
                paddingBottom = host.paddingBottomPx,
                margin = dp(MENU_MARGIN_DP, host.density),
                // The teardrops hang `gap` plus half a shape below the last selected
                // line; clear them so a flipped menu never covers the handles.
                belowClearance = paint.handleGap + paint.handleHalfSize,
            )
        }
    }

    /**
     * Shows the Copy/Cut/Paste menu at a pointer (right click, T-0030 Q-T30-5).
     *
     * The caller has already resolved the selection and reports whether Copy/Cut may be
     * used; Paste depends on the clipboard. Both flags and the pointer placement stay
     * here so the menu object never leaves this controller.
     */
    fun showContextMenuAt(
        pointX: Float,
        pointY: Float,
        copyEnabled: Boolean,
    ) {
        menu.show(
            pasteEnabled = clipboardPlainText() != null,
            copyEnabled = copyEnabled,
            cutEnabled = copyEnabled,
        ) { menuWidth, menuHeight ->
            SelectionMenuGeometry.placementForPoint(
                pointX = pointX,
                pointY = pointY,
                menuWidth = menuWidth,
                menuHeight = menuHeight,
                viewWidth = host.widthPx,
                viewHeight = host.heightPx,
                paddingTop = host.paddingTopPx,
                paddingBottom = host.paddingBottomPx,
                margin = dp(MENU_MARGIN_DP, host.density),
            )
        }
    }

    private fun clipboardManager(): ClipboardManager? = host.viewContext.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager

    /**
     * Plain text on the clipboard, or `null` for an empty/URI/Intent clip.
     *
     * URI and Intent clips are ignored on purpose (T-0031): pasting a file path or a
     * share target into a document is not a text edit.
     */
    private fun clipboardPlainText(): String? {
        val clip =
            try {
                clipboardManager()?.primaryClip
            } catch (error: SecurityException) {
                Log.w(LOG_TAG, "clipboard read denied", error)
                null
            } ?: return null
        if (clip.itemCount == 0) return null
        val item = clip.getItemAt(0)
        if (item.uri != null || item.intent != null) return null
        return item.text?.toString()
    }

    /** Copy (or cut) the selection; Rust supplies the bounded text (Q-T31-6). */
    fun copySelection(deleteAfterCopy: Boolean) {
        val state = host.session.selection()
        selection.selection = state
        if (state.isEmpty) {
            dismissSelectionMenu()
            return
        }
        val text = host.session.selectedText(EditorSelectionState.MAX_SELECTED_TEXT_BYTES)
        if (text.isEmpty()) {
            Log.w(LOG_TAG, "selection copy produced no text (bytes=${state.byteCount})")
            dismissSelectionMenu()
            return
        }
        val manager = clipboardManager()
        if (manager == null) {
            toast(R.string.editor_clipboard_failed)
            dismissSelectionMenu()
            return
        }
        try {
            manager.setPrimaryClip(ClipData.newPlainText(host.viewContext.getString(R.string.app_name), text))
        } catch (error: RuntimeException) {
            Log.w(LOG_TAG, "clipboard write failed", error)
            toast(R.string.editor_clipboard_failed)
            dismissSelectionMenu()
            return
        }
        dismissSelectionMenu()
        val truncated = state.byteCount > EditorSelectionState.MAX_SELECTED_TEXT_BYTES
        if (truncated) {
            // A cut would delete more than it copied: copy the prefix, keep the text.
            toast(
                host.viewContext.getString(
                    R.string.editor_selection_too_large,
                    android.text.format.Formatter.formatShortFileSize(
                        host.viewContext,
                        EditorSelectionState.MAX_SELECTED_TEXT_BYTES.toLong(),
                    ),
                ),
            )
            return
        }
        if (deleteAfterCopy) {
            host.session.deleteRange(state.startByte, state.endByte)
            scroll.refreshViewport()
            selectionController.notifySelectionChanged()
        }
    }

    /** Insert clipboard text at the caret, replacing the selection (one undo step). */
    fun pasteFromClipboard() {
        dismissSelectionMenu()
        val text = clipboardPlainText()
        if (text == null) {
            toast(R.string.editor_paste_unsupported)
            return
        }
        if (text.isEmpty()) return
        host.session.insertText(text)
        scroll.refreshViewport()
        selectionController.notifySelectionChanged()
    }

    private fun toast(message: Int) {
        Toast.makeText(host.viewContext, message, Toast.LENGTH_SHORT).show()
    }

    private fun toast(message: String) {
        Toast.makeText(host.viewContext, message, Toast.LENGTH_SHORT).show()
    }
}
