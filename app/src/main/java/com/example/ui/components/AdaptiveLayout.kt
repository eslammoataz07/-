package com.example.ui.components

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

enum class WidthClass {
    COMPACT,
    MEDIUM,
    EXPANDED
}

@Composable
fun rememberWidthClass(): WidthClass {
    val configuration = LocalConfiguration.current
    val screenWidthDp = configuration.screenWidthDp
    return remember(screenWidthDp) {
        when {
            screenWidthDp < 600 -> WidthClass.COMPACT
            screenWidthDp < 840 -> WidthClass.MEDIUM
            else -> WidthClass.EXPANDED
        }
    }
}

fun Modifier.dialogMaxWidth(max: Dp = 560.dp): Modifier =
    this.widthIn(max = max).fillMaxWidth()
