package com.hbcao.rcode.editor

import android.content.Context
import android.graphics.Rect
import com.hbcao.rcode.state.ActionBarItemId

/**
 * Fake [EditorViewHost] for the JVM tests of the editor controllers (T-0085 Q-T85-6).
 *
 * Only the geometry the controllers read is mutable; every platform call is a no-op that
 * records how often it happened, so a test can assert "one repaint per applied highlight
 * version" without a device. [viewContext] deliberately fails: the controllers under test
 * must never reach the platform (their KDoc forbids it), so an accidental read fails the
 * test instead of silently doing nothing.
 */
internal class FakeEditorViewHost(
    override val session: EditorSessionApi,
    override var widthPx: Int = 400,
    override var heightPx: Int = 200,
    override var paddingLeftPx: Int = 0,
    override var paddingTopPx: Int = 0,
    override var paddingRightPx: Int = 0,
    override var paddingBottomPx: Int = 0,
) : EditorViewHost {
    override val density: Float = 2f

    override val displayHeightPx: Int = 2_000

    override val inputHandler: EditorInputHandler = EditorInputHandler(session)

    override var focused: Boolean = false

    override var hasWindowFocus: Boolean = false

    override var attachedToWindow: Boolean = false

    /** Versions reported through [onVersionChanged], in call order. */
    val versionChanges: MutableList<Long> = mutableListOf()

    /** How often [invalidate] ran; the renderer test asserts one repaint per version. */
    var invalidateCalls: Int = 0
        private set

    override val viewContext: Context
        get() = error("controllers must not read the Context")

    override fun requestFocus(): Boolean = false

    override fun clearFocus() = Unit

    override fun invalidate() {
        invalidateCalls += 1
    }

    override fun postInvalidateOnAnimation() = Unit

    override fun postOnAnimation(action: Runnable) = Unit

    override fun post(action: Runnable): Boolean = true

    override fun postDelayed(
        action: Runnable,
        delayMillis: Long,
    ): Boolean = true

    override fun removeCallbacks(action: Runnable): Boolean = true

    override fun showKeyboard() = Unit

    override fun updateImeSelection(
        startUtf16: Int,
        endUtf16: Int,
    ) = Unit

    override fun restartInput() = Unit

    override fun setHostBackgroundColor(color: Int) = Unit

    override fun spToPx(value: Float): Float = value

    override fun getWindowVisibleDisplayFrame(outRect: Rect) = Unit

    override fun performClick(): Boolean = true

    override val onVersionChanged: (Long) -> Unit = { version -> versionChanges += version }

    override val onSaveRequested: () -> Unit = {}

    override val onEditorInteraction: () -> Unit = {}

    override val onHardwareModifiersChanged: (ctrl: Boolean, shift: Boolean) -> Unit = { _, _ -> }

    override val onHardwareActionChanged: (ActionBarItemId?) -> Unit = {}

    override val onWrapColumnsRequested: (Int) -> Unit = {}
}
