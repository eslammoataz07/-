package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged

/**
 * Default safe bottom clearance for lists hosted inside a [androidx.compose.material3.Scaffold]
 * with a Floating Action Button (56.dp FAB + 16.dp Scaffold inset + generous breathing room).
 */
val FabSafeBottomBase: Dp = 96.dp

/**
 * Computes safe bottom padding so the last item in a scrollable list/grid clears the FAB
 * completely across compact/wide screens, RTL layouts, extended FABs, and larger font scales.
 */
@Composable
fun fabSafeBottomPadding(
    isExtendedFab: Boolean = false,
    extraBottom: Dp = 0.dp
): Dp {
    val fontScale = LocalDensity.current.fontScale
    val widthClass = rememberWidthClass()
    val fontBonus = if (fontScale > 1f) ((fontScale - 1f) * 28f).dp else 0.dp
    val extendedBonus = if (isExtendedFab) 12.dp else 0.dp
    val wideBonus = if (widthClass != WidthClass.COMPACT) 8.dp else 0.dp
    return FabSafeBottomBase + fontBonus + extendedBonus + wideBonus + extraBottom
}

/**
 * Builds a [PaddingValues] whose bottom inset clears the FAB.
 */
@Composable
fun fabSafeContentPadding(
    horizontal: Dp = 0.dp,
    top: Dp = 0.dp,
    bottom: Dp = 0.dp,
    isExtendedFab: Boolean = false
): PaddingValues = PaddingValues(
    start = horizontal,
    top = top,
    end = horizontal,
    bottom = fabSafeBottomPadding(isExtendedFab = isExtendedFab, extraBottom = bottom)
)

/**
 * Tracks whether a FAB should be visible for a [LazyListState]:
 * - Hidden while scrolling down
 * - Shown immediately when scrolling up or reaching the top of the list
 * - Shown again shortly after scrolling stops so adding remains reachable at any position
 */
@Composable
fun rememberFabVisibility(listState: LazyListState): Boolean {
    var visible by remember(listState) { mutableStateOf(true) }
    var previousIndex by remember(listState) { mutableIntStateOf(listState.firstVisibleItemIndex) }
    var previousOffset by remember(listState) { mutableIntStateOf(listState.firstVisibleItemScrollOffset) }

    LaunchedEffect(listState) {
        snapshotFlow {
            Triple(
                listState.firstVisibleItemIndex,
                listState.firstVisibleItemScrollOffset,
                listState.isScrollInProgress
            )
        }
            .distinctUntilChanged()
            .collect { (index, offset, scrolling) ->
                val isAtTop = index == 0 && offset == 0
                if (isAtTop) {
                    visible = true
                } else if (scrolling) {
                    val scrollingDown = index > previousIndex ||
                        (index == previousIndex && offset > previousOffset + 4)
                    val scrollingUp = index < previousIndex ||
                        (index == previousIndex && offset < previousOffset - 4)
                    if (scrollingDown) {
                        visible = false
                    } else if (scrollingUp) {
                        visible = true
                    }
                }
                previousIndex = index
                previousOffset = offset
            }
    }

    LaunchedEffect(listState, listState.isScrollInProgress) {
        if (!listState.isScrollInProgress && !visible) {
            delay(180L)
            visible = true
        }
    }

    return visible
}

/**
 * Grid variant of [rememberFabVisibility] for [LazyVerticalGrid] / [LazyGridState].
 */
@Composable
fun rememberFabVisibility(gridState: LazyGridState): Boolean {
    var visible by remember(gridState) { mutableStateOf(true) }
    var previousIndex by remember(gridState) { mutableIntStateOf(gridState.firstVisibleItemIndex) }
    var previousOffset by remember(gridState) { mutableIntStateOf(gridState.firstVisibleItemScrollOffset) }

    LaunchedEffect(gridState) {
        snapshotFlow {
            Triple(
                gridState.firstVisibleItemIndex,
                gridState.firstVisibleItemScrollOffset,
                gridState.isScrollInProgress
            )
        }
            .distinctUntilChanged()
            .collect { (index, offset, scrolling) ->
                val isAtTop = index == 0 && offset == 0
                if (isAtTop) {
                    visible = true
                } else if (scrolling) {
                    val scrollingDown = index > previousIndex ||
                        (index == previousIndex && offset > previousOffset + 4)
                    val scrollingUp = index < previousIndex ||
                        (index == previousIndex && offset < previousOffset - 4)
                    if (scrollingDown) {
                        visible = false
                    } else if (scrollingUp) {
                        visible = true
                    }
                }
                previousIndex = index
                previousOffset = offset
            }
    }

    LaunchedEffect(gridState, gridState.isScrollInProgress) {
        if (!gridState.isScrollInProgress && !visible) {
            delay(180L)
            visible = true
        }
    }

    return visible
}

/**
 * Standard fade+scale visibility wrapper for FABs reacting to scroll state.
 */
@Composable
fun FabSafeAnimatedVisibility(
    visible: Boolean,
    content: @Composable () -> Unit
) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn() + scaleIn(initialScale = 0.85f),
        exit = fadeOut() + scaleOut(targetScale = 0.85f)
    ) {
        content()
    }
}
