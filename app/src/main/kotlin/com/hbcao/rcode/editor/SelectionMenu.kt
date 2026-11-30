package com.hbcao.rcode.editor

import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.View.MeasureSpec
import android.widget.PopupWindow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.findViewTreeCompositionContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.lifecycle.findViewTreeViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.findViewTreeSavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.hbcao.rcode.R
import com.hbcao.rcode.icons.ContentCopy
import com.hbcao.rcode.icons.ContentCut
import com.hbcao.rcode.icons.ContentPaste
import kotlin.math.roundToInt

/**
 * Floating Copy / Cut / Paste menu for the current selection (T-0031, Q-T31-5).
 *
 * Implemented as a [PopupWindow] whose content is a [ComposeView], so the buttons
 * reuse Compose theming and the editor view stays a single custom `View` (no extra
 * child views, ADR-0002). The popup is not focusable: the IME keeps working, and an
 * outside touch dismisses it.
 *
 * Since T-0030 the menu is also the editor's right-click context menu: it can be
 * placed at a pointer instead of over the selection, and Copy/Cut can be disabled
 * when there is nothing selected (Q-T30-5). Placement is always supplied by the
 * caller, because only the `EditorView` knows the anchor geometry.
 *
 * The content joins the anchor's composition through
 * [findViewTreeCompositionContext] so it does not need its own window recomposer,
 * and the activity's lifecycle/saved-state/ViewModel owners are copied onto it as
 * well: `ComposeView` resolves `LocalLifecycleOwner` from the view tree even when a
 * parent composition is supplied. A popup is not part of the activity's view tree,
 * so both steps are required.
 *
 * Placement is delegated to a lambda so the window can be measured first and the
 * final position computed from the real menu size (the `EditorView` supplies
 * [SelectionMenuGeometry.placement] with the selection block or the pointer in view
 * coordinates).
 */
internal class SelectionMenu(
    private val anchor: View,
    private val onCopy: () -> Unit,
    private val onCut: () -> Unit,
    private val onPaste: () -> Unit,
) {
    private val pasteEnabled = mutableStateOf(true)
    private val copyEnabled = mutableStateOf(true)
    private val cutEnabled = mutableStateOf(true)

    private val content =
        ComposeView(anchor.context).apply {
            setContent {
                SelectionMenuContent(
                    copyEnabled = copyEnabled.value,
                    cutEnabled = cutEnabled.value,
                    pasteEnabled = pasteEnabled.value,
                    onCopy = onCopy,
                    onCut = onCut,
                    onPaste = onPaste,
                )
            }
        }

    private val popup =
        PopupWindow(content).apply {
            isOutsideTouchable = true
            isFocusable = false
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            elevation = anchor.resources.displayMetrics.density * 8f
        }

    /** `true` while the popup is attached. */
    val isShowing: Boolean
        get() = popup.isShowing

    /**
     * Shows the menu at the position computed by [place].
     *
     * [copyEnabled] / [cutEnabled] default to `true` for the selection menu; the
     * right-click entry point passes `false` when nothing is selected, so the menu can
     * still offer Paste (Q-T30-5).
     *
     * The content is composed by the anchor's recomposer (with the activity's view
     * tree owners copied over), measured first, and only then placed with absolute
     * screen coordinates. `PopupWindow.update(View, ...)` must not be used here: it
     * re-runs Android's dropdown fitting, which flips or clamps the window against
     * the display frame and made the menu land on the selected text or over the
     * bottom bar. A broken popup must never take the editor down: failures are
     * logged and the menu stays hidden.
     */
    fun show(
        pasteEnabled: Boolean,
        copyEnabled: Boolean = true,
        cutEnabled: Boolean = true,
        place: (menuWidth: Int, menuHeight: Int) -> SelectionMenuGeometry.Placement,
    ) {
        val parent = anchor.findViewTreeCompositionContext()
        val lifecycleOwner = anchor.findViewTreeLifecycleOwner()
        if (parent == null || lifecycleOwner == null) return
        try {
            prepareComposition(parent, lifecycleOwner)
            this.pasteEnabled.value = pasteEnabled
            this.copyEnabled.value = copyEnabled
            this.cutEnabled.value = cutEnabled
            // Build composition eagerly so the menu can be measured and placed before
            // its first frame; fall back to an estimate if the platform refuses to
            // compose a detached view, and correct it once attached.
            val size = measureContent() ?: estimatedSize()
            val placement = place(size.width, size.height)
            val location = locationInWindow()
            val x = location[0] + placement.x.roundToInt()
            val y = location[1] + placement.y.roundToInt()
            if (popup.isShowing) {
                popup.update(x, y, size.width, size.height)
            } else {
                popup.showAtLocation(anchor, Gravity.NO_GRAVITY, x, y)
            }
            content.post { if (popup.isShowing) reposition(place) }
        } catch (error: RuntimeException) {
            Log.w(LOG_TAG, "selection menu failed to show", error)
            dismiss()
        }
    }

    /** Hides the menu; safe to call when it is not showing. */
    fun dismiss() {
        if (popup.isShowing) popup.dismiss()
    }

    /**
     * Joins the anchor's composition and copies the view tree owners onto the popup
     * content. Both are required: the shared composition avoids a window recomposer,
     * while `AndroidComposeView.onAttachedToWindow` still checks `ViewTreeLifecycleOwner`.
     */
    private fun prepareComposition(
        parent: androidx.compose.runtime.CompositionContext,
        lifecycleOwner: androidx.lifecycle.LifecycleOwner,
    ) {
        if (content.hasComposition) return
        content.setParentCompositionContext(parent)
        content.setViewTreeLifecycleOwner(lifecycleOwner)
        anchor.findViewTreeSavedStateRegistryOwner()?.let { content.setViewTreeSavedStateRegistryOwner(it) }
        anchor.findViewTreeViewModelStoreOwner()?.let { content.setViewTreeViewModelStoreOwner(it) }
        runCatching { content.createComposition() }
            .onFailure { error -> Log.w(LOG_TAG, "selection menu composition failed", error) }
    }

    private fun measureContent(): MenuSize? {
        content.measure(
            MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED),
            MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED),
        )
        val width = content.measuredWidth
        val height = content.measuredHeight
        return if (width > 0 && height > 0) MenuSize(width, height) else null
    }

    /** Roughly three 48 dp icon buttons; only used until the real measurement exists. */
    private fun estimatedSize(): MenuSize {
        val density = anchor.resources.displayMetrics.density
        return MenuSize((3 * 48 * density).roundToInt() + 8, (48 * density).roundToInt())
    }

    private fun reposition(place: (menuWidth: Int, menuHeight: Int) -> SelectionMenuGeometry.Placement) {
        val size = measureContent() ?: return
        val placement = place(size.width, size.height)
        val location = locationInWindow()
        popup.update(
            location[0] + placement.x.roundToInt(),
            location[1] + placement.y.roundToInt(),
            size.width,
            size.height,
        )
    }

    /**
     * Anchor position in window coordinates. `PopupWindow.update(View, ...)` uses
     * `getLocationInWindow` too, so the popup window is positioned in the same space;
     * screen coordinates would double-count the status bar inset.
     */
    private fun locationInWindow(): IntArray = IntArray(2).also { anchor.getLocationInWindow(it) }

    private data class MenuSize(
        val width: Int,
        val height: Int,
    )

    private companion object {
        const val LOG_TAG = "rcode-editor"
    }
}

/** Buttons of the selection menu; only plain text actions for M1 (Q-T31-4). */
@Composable
private fun SelectionMenuContent(
    copyEnabled: Boolean,
    cutEnabled: Boolean,
    pasteEnabled: Boolean,
    onCopy: () -> Unit,
    onCut: () -> Unit,
    onPaste: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh, // rgb(236, 230, 240)
    ) {
        Row {
            IconButton(onClick = onCopy, enabled = copyEnabled) {
                Icon(
                    imageVector = ContentCopy,
                    contentDescription = stringResource(R.string.action_copy),
                    modifier = Modifier.size(18.dp),
                )
            }
            IconButton(onClick = onCut, enabled = cutEnabled) {
                Icon(
                    imageVector = ContentCut,
                    contentDescription = stringResource(R.string.action_cut),
                    modifier = Modifier.size(18.dp),
                )
            }
            IconButton(onClick = onPaste, enabled = pasteEnabled) {
                Icon(
                    imageVector = ContentPaste,
                    contentDescription = stringResource(R.string.action_paste),
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}
