package com.hbcao.rcode.ui.sidebar

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.material3.DrawerDefaults
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.hbcao.rcode.ui.sidebar.WorkspaceTab
import kotlin.math.roundToInt

internal const val WORKSPACE_DRAWER_TAG: String = "workspace_drawer"

@Composable
fun SidebarDrawer(
    isOpen: Boolean,
    onOpenChange: (Boolean) -> Unit,
    drawerContent: @Composable () -> Unit,
    content: @Composable () -> Unit,
) {
    val drawerWidthFraction = 0.75f
    val configuration = LocalConfiguration.current
    val density = LocalDensity.current
    val drawerWidthPx =
        with(density) {
            (configuration.screenWidthDp * drawerWidthFraction).dp.toPx()
        }

    // 1) 偏移动画：0f = 完全打开，-drawerWidthPx = 完全关闭
    val offsetX = remember { Animatable(if (isOpen) 0f else -drawerWidthPx) }
    LaunchedEffect(isOpen, drawerWidthPx) {
        offsetX.animateTo(
            targetValue = if (isOpen) 0f else -drawerWidthPx,
            animationSpec = tween(durationMillis = 250, easing = FastOutSlowInEasing),
        )
    }

    // 2) 打开时清焦点 + 收键盘
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    LaunchedEffect(isOpen) {
        if (isOpen) {
            focusManager.clearFocus(force = true)
            keyboardController?.hide()
        }
    }

    Box(Modifier.fillMaxSize()) {
        content()

        // 遮罩：覆盖全屏，拦截主内容交互；drawer 本体在它之上
        AnimatedVisibility(
            visible = isOpen,
            enter = fadeIn(tween(250)),
            exit = fadeOut(tween(250)),
        ) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(DrawerDefaults.scrimColor)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                    ) { onOpenChange(false) },
            )
        }

        // drawer 本体：复用 ModalDrawerSheet 做样式容器
        ModalDrawerSheet(
            modifier =
                Modifier
                    .fillMaxHeight()
                    .fillMaxWidth(drawerWidthFraction)
                    // lambda 版本 offset：只在 layout 阶段读 Animatable.value，不触发重组
                    .offset { IntOffset(offsetX.value.roundToInt(), 0) }
                    .testTag(WORKSPACE_DRAWER_TAG),
        ) {
            drawerContent()
        }
    }
}
