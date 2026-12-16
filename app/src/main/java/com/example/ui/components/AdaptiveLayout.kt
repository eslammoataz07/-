package com.example.ui.components

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

enum class WidthClass {
    COMPACT,
    MEDIUM,
    EXPANDED
}

@Composable
fun rememberWidthClass(): WidthClass {
    val containerWidthPx = LocalWindowInfo.current.containerSize.width
    val density = LocalDensity.current
    val screenWidthDp = with(density) { containerWidthPx.toDp().value }
    return remember(screenWidthDp) {
        when {
            screenWidthDp < 600f -> WidthClass.COMPACT
            screenWidthDp < 840f -> WidthClass.MEDIUM
            else -> WidthClass.EXPANDED
        }
    }
}

fun Modifier.dialogMaxWidth(max: Dp = 560.dp): Modifier =
    this.widthIn(max = max).fillMaxWidth()
