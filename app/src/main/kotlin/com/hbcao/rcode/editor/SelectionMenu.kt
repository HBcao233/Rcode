package com.hbcao.rcode.editor

import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.View.MeasureSpec
import android.widget.PopupWindow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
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
 * Floating Copy / Cut / Paste menu for a non-empty selection (T-0031, Q-T31-5).
 *
 * Implemented as a [PopupWindow] whose content is a [ComposeView], so the buttons
 * reuse Compose theming and the editor view stays a single custom `View` (no extra
 * child views, ADR-0002). The popup is not focusable: the IME keeps working, and an
 * outside touch dismisses it.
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
 * [SelectionMenuGeometry.placement] with the selection block in view coordinates).
 */
internal class SelectionMenu(
    private val anchor: View,
    private val onCopy: () -> Unit,
    private val onCut: () -> Unit,
    private val onPaste: () -> Unit,
) {
    private val pasteEnabled = mutableStateOf(true)

    private val content =
        ComposeView(anchor.context).apply {
            setContent {
                SelectionMenuContent(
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
     * The content is composed by the anchor's recomposer, so no lifecycle owner has
     * to be installed on the popup. The popup is first shown, then measured and
     * moved to its final position in the same frame, because a detached `ComposeView`
     * reports a zero size. A broken popup must never take the editor down: failures
     * are logged and the menu stays hidden.
     */
    fun show(
        pasteEnabled: Boolean,
        place: (menuWidth: Int, menuHeight: Int) -> SelectionMenuGeometry.Placement,
    ) {
        val parent = anchor.findViewTreeCompositionContext()
        val lifecycleOwner = anchor.findViewTreeLifecycleOwner()
        if (parent == null || lifecycleOwner == null) return
        try {
            if (!content.hasComposition) {
                content.setParentCompositionContext(parent)
                content.setViewTreeLifecycleOwner(lifecycleOwner)
                anchor.findViewTreeSavedStateRegistryOwner()?.let { content.setViewTreeSavedStateRegistryOwner(it) }
                anchor.findViewTreeViewModelStoreOwner()?.let { content.setViewTreeViewModelStoreOwner(it) }
            }
            this.pasteEnabled.value = pasteEnabled
            if (!popup.isShowing) {
                popup.showAtLocation(anchor, Gravity.NO_GRAVITY, 0, 0)
            }
            reposition(place)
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

    private fun reposition(place: (menuWidth: Int, menuHeight: Int) -> SelectionMenuGeometry.Placement) {
        content.measure(MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        val width = content.measuredWidth
        val height = content.measuredHeight
        if (width <= 0 || height <= 0) return
        val placement = place(width, height)
        popup.update(anchor, placement.x.roundToInt(), placement.y.roundToInt(), width, height)
    }

    private companion object {
        const val LOG_TAG = "rcode-editor"
    }
}

/** Buttons of the selection menu; only plain text actions for M1 (Q-T31-4). */
@Composable
private fun SelectionMenuContent(
    pasteEnabled: Boolean,
    onCopy: () -> Unit,
    onCut: () -> Unit,
    onPaste: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh, // rgb(236, 230, 240)
    ) {
        Row(modifier = Modifier.padding(horizontal = 4.dp)) {
            IconButton(onClick = onCopy) {
                Icon(
                    imageVector = ContentCopy,
                    contentDescription = stringResource(R.string.action_copy),
                    modifier = Modifier.size(20.dp),
                )
            }
            IconButton(onClick = onCut) {
                Icon(
                    imageVector = ContentCut,
                    contentDescription = stringResource(R.string.action_cut),
                    modifier = Modifier.size(20.dp),
                )
            }
            IconButton(onClick = onPaste, enabled = pasteEnabled) {
                Icon(
                    imageVector = ContentPaste,
                    contentDescription = stringResource(R.string.action_paste),
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}
