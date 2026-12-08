/*
Source: https://fonts.google.com/icons?icon.size=24&icon.color=%231f1f1f&icon.platform=android&icon.query=Add&selected=Material+Symbols+Outlined:add:FILL@1;wght@400;GRAD@0;opsz@24
*/
package com.hbcao.rcode.icons

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

@Suppress("CheckReturnValue")
public val Add: ImageVector
    get() {
        if (_add != null) {
            return _add!!
        }
        _add =
            ImageVector
                .Builder(
                    name = "add",
                    defaultWidth = 24.dp,
                    defaultHeight = 24.dp,
                    viewportWidth = 24f,
                    viewportHeight = 24f,
                ).apply {
                    path(
                        fill = SolidColor(Color.Black),
                        fillAlpha = 1f,
                        stroke = null,
                        strokeAlpha = 1f,
                        strokeLineWidth = 1f,
                        strokeLineCap = StrokeCap.Butt,
                        strokeLineJoin = StrokeJoin.Bevel,
                        strokeLineMiter = 1f,
                        pathFillType = PathFillType.Companion.NonZero,
                    ) {
                        moveTo(11f, 13f)
                        horizontalLineTo(5f)
                        verticalLineTo(11f)
                        horizontalLineTo(11f)
                        verticalLineTo(5f)
                        horizontalLineTo(13f)
                        verticalLineTo(11f)
                        horizontalLineTo(19f)
                        verticalLineTo(13f)
                        horizontalLineTo(13f)
                        verticalLineTo(19f)
                        horizontalLineTo(11f)
                        close()
                    }
                }.build()
        return _add!!
    }

@Suppress("ObjectPropertyName")
private var _add: ImageVector? = null
