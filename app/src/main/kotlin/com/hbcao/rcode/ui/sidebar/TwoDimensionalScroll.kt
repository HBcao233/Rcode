package com.hbcao.rcode.ui.sidebar

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.DecayAnimationSpec
import androidx.compose.animation.core.exponentialDecay
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * Two-dimensional drag and fling support for a vertically lazy list paired with a
 * horizontal [ScrollState].
 *
 * The child list must disable its own user scrolling and be measured with an
 * unbounded width; this modifier routes one drag gesture to both scroll states so
 * diagonal drags move both axes at the same time.
 */
internal fun Modifier.twoDimensionalScroll(
    horizontalState: ScrollState,
    verticalState: LazyListState,
    scope: CoroutineScope,
): Modifier =
    pointerInput(horizontalState, verticalState, scope) {
        val decay = exponentialDecay<Float>()
        val minimumFlingVelocity = viewConfiguration.minimumFlingVelocity
        var velocityTracker = VelocityTracker()
        var flingJob: Job? = null

        detectDragGestures(
            onDragStart = {
                flingJob?.cancel()
                velocityTracker = VelocityTracker()
            },
            onDrag = { change, dragAmount ->
                change.consume()
                velocityTracker.addPosition(change.uptimeMillis, change.position)
                horizontalState.dispatchRawDelta(-dragAmount.x)
                verticalState.dispatchRawDelta(-dragAmount.y)
            },
            onDragEnd = {
                val velocity = velocityTracker.calculateVelocity()
                flingJob =
                    scope.launch {
                        coroutineScope {
                            launch {
                                flingAxis(
                                    fingerVelocity = velocity.x,
                                    minimumVelocity = minimumFlingVelocity,
                                    decay = decay,
                                ) { delta -> horizontalState.dispatchRawDelta(delta) }
                            }
                            launch {
                                flingAxis(
                                    fingerVelocity = velocity.y,
                                    minimumVelocity = minimumFlingVelocity,
                                    decay = decay,
                                ) { delta -> verticalState.dispatchRawDelta(delta) }
                            }
                        }
                    }
            },
            onDragCancel = {
                flingJob?.cancel()
            },
        )
    }

private suspend fun flingAxis(
    fingerVelocity: Float,
    minimumVelocity: Float,
    decay: DecayAnimationSpec<Float>,
    dispatchDelta: (Float) -> Unit,
) {
    if (abs(fingerVelocity) < minimumVelocity) return
    val animation = Animatable(0f)
    var previous = 0f
    animation.animateDecay(
        initialVelocity = -fingerVelocity,
        animationSpec = decay,
    ) {
        val delta = value - previous
        previous = value
        dispatchDelta(delta)
    }
}
