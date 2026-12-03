package com.example.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.hypot
import kotlin.math.roundToInt

object PatternLockUtils {
    const val MIN_PATTERN_DOTS = 5
    const val MSG_PATTERN_TOO_SHORT = "النقش لا يقل عن 5 نقاط"
    const val MSG_PATTERN_WEAK = "النقش ضعيف، اختر نقشاً آخر"
    const val MSG_PATTERN_INVALID = "النقش غير صحيح"
    const val MSG_PATTERN_ENABLED = "تم تفعيل النقش"
    const val MSG_PATTERN_DUPLICATE = "لا يمكن تكرار النقطة في النقش"

    fun formatPatternSecret(pattern: List<Int>): String {
        return "PATTERN:${pattern.joinToString("-")}"
    }

    /**
     * Validates pattern rules:
     * - Minimum 5 dots
     * - Dots within 0..8 and no duplicate dots
     * - Rejects straight-line or simple sequential patterns (e.g., 0-1-2-3-4)
     */
    fun validatePattern(pattern: List<Int>): Result<List<Int>> {
        if (pattern.any { it !in 0..8 }) {
            return Result.failure(IllegalArgumentException(MSG_PATTERN_INVALID))
        }
        if (pattern.distinct().size != pattern.size) {
            return Result.failure(IllegalArgumentException(MSG_PATTERN_DUPLICATE))
        }
        if (pattern.size < MIN_PATTERN_DOTS) {
            return Result.failure(IllegalArgumentException(MSG_PATTERN_TOO_SHORT))
        }
        if (isWeakPattern(pattern)) {
            return Result.failure(IllegalArgumentException(MSG_PATTERN_WEAK))
        }
        return Result.success(pattern)
    }

    fun isWeakPattern(pattern: List<Int>): Boolean {
        if (pattern.size < MIN_PATTERN_DOTS) return true
        // 1. Constant step sequence (e.g. 0-1-2-3-4, 1-2-3-4-5, 4-3-2-1-0, 8-7-6-5-4)
        val diffs = pattern.zipWithNext { a, b -> b - a }
        if (diffs.distinct().size == 1) {
            return true
        }
        // 2. All points on the same row or same column (collinear straight line)
        val rows = pattern.map { it / 3 }.distinct()
        val cols = pattern.map { it % 3 }.distinct()
        if (rows.size == 1 || cols.size == 1) {
            return true
        }
        return false
    }

    /**
     * Returns the intermediate dot index (0..8) if [from] and [to] skip over a center dot on a straight line.
     */
    fun intermediateDot(from: Int, to: Int): Int? {
        val r1 = from / 3
        val c1 = from % 3
        val r2 = to / 3
        val c2 = to % 3
        val dr = r2 - r1
        val dc = c2 - c1
        if (dr % 2 == 0 && dc % 2 == 0) {
            val midR = (r1 + r2) / 2
            val midC = (c1 + c2) / 2
            return midR * 3 + midC
        }
        return null
    }
}

@Composable
fun PatternLockView(
    onComplete: (List<Int>) -> Unit,
    showPath: Boolean = true,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    val currentOnComplete by rememberUpdatedState(onComplete)
    val selectedDots = remember { mutableStateListOf<Int>() }
    var currentFingerPos by remember { mutableStateOf<Offset?>(null) }

    val primaryColor = MaterialTheme.colorScheme.primary
    val onSurfaceVariantColor = MaterialTheme.colorScheme.onSurfaceVariant
    val outlineColor = MaterialTheme.colorScheme.outline
    val surfaceVariantColor = MaterialTheme.colorScheme.surfaceVariant

    // Force LTR inside the pattern lock grid so dots 0..8 never mirror in RTL
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        BoxWithConstraints(
            modifier = modifier
                .size(260.dp)
                .testTag("pattern_lock_view"),
            contentAlignment = Alignment.Center
        ) {
            val density = LocalDensity.current
            val widthPx = with(density) { maxWidth.toPx() }
            val heightPx = with(density) { maxHeight.toPx() }
            val sidePx = minOf(widthPx, heightPx)
            val cellSizePx = sidePx / 3f
            val hitRadiusPx = cellSizePx * 0.42f
            val touchTargetDp = 48.dp
            val touchTargetPx = with(density) { touchTargetDp.toPx() }

            fun dotCenter(index: Int): Offset {
                val row = index / 3
                val col = index % 3
                val offsetX = (widthPx - sidePx) / 2f
                val offsetY = (heightPx - sidePx) / 2f
                return Offset(
                    x = offsetX + col * cellSizePx + cellSizePx / 2f,
                    y = offsetY + row * cellSizePx + cellSizePx / 2f
                )
            }

            fun addDotWithIntermediate(dotIndex: Int) {
                if (dotIndex !in 0..8 || selectedDots.contains(dotIndex)) return
                val last = selectedDots.lastOrNull()
                if (last != null) {
                    val mid = PatternLockUtils.intermediateDot(last, dotIndex)
                    if (mid != null && !selectedDots.contains(mid)) {
                        selectedDots.add(mid)
                    }
                }
                selectedDots.add(dotIndex)
            }

            fun findHitDot(pos: Offset): Int? {
                for (i in 0..8) {
                    val center = dotCenter(i)
                    if (hypot(pos.x - center.x, pos.y - center.y) <= hitRadiusPx) {
                        return i
                    }
                }
                return null
            }

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(enabled) {
                        if (!enabled) return@pointerInput
                        detectDragGestures(
                            onDragStart = { startOffset ->
                                selectedDots.clear()
                                currentFingerPos = startOffset
                                findHitDot(startOffset)?.let { addDotWithIntermediate(it) }
                            },
                            onDrag = { change, _ ->
                                change.consume()
                                val pos = change.position
                                currentFingerPos = pos
                                findHitDot(pos)?.let { addDotWithIntermediate(it) }
                            },
                            onDragEnd = {
                                currentFingerPos = null
                                if (selectedDots.isNotEmpty()) {
                                    val completed = selectedDots.toList()
                                    selectedDots.clear()
                                    currentOnComplete(completed)
                                }
                            },
                            onDragCancel = {
                                currentFingerPos = null
                                selectedDots.clear()
                            }
                        )
                    }
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    // Draw connecting path if showPath is enabled
                    if (showPath && selectedDots.isNotEmpty()) {
                        val path = Path()
                        val firstCenter = dotCenter(selectedDots.first())
                        path.moveTo(firstCenter.x, firstCenter.y)
                        for (i in 1 until selectedDots.size) {
                            val pt = dotCenter(selectedDots[i])
                            path.lineTo(pt.x, pt.y)
                        }
                        currentFingerPos?.let { finger ->
                            path.lineTo(finger.x, finger.y)
                        }
                        drawPath(
                            path = path,
                            color = primaryColor.copy(alpha = 0.65f),
                            style = Stroke(
                                width = 6.dp.toPx(),
                                cap = StrokeCap.Round,
                                join = StrokeJoin.Round
                            )
                        )
                    }

                    // Draw 9 dots (0..8)
                    for (i in 0..8) {
                        val center = dotCenter(i)
                        val isSelected = selectedDots.contains(i)
                        val highlightDot = isSelected && showPath

                        // Outer ring
                        drawCircle(
                            color = if (highlightDot) primaryColor.copy(alpha = 0.22f) else surfaceVariantColor.copy(alpha = 0.7f),
                            radius = if (highlightDot) 22.dp.toPx() else 18.dp.toPx(),
                            center = center
                        )
                        drawCircle(
                            color = if (highlightDot) primaryColor else outlineColor.copy(alpha = 0.6f),
                            radius = if (highlightDot) 22.dp.toPx() else 18.dp.toPx(),
                            center = center,
                            style = Stroke(width = 2.dp.toPx())
                        )
                        // Inner dot
                        drawCircle(
                            color = if (highlightDot) primaryColor else onSurfaceVariantColor,
                            radius = if (highlightDot) 8.dp.toPx() else 6.dp.toPx(),
                            center = center
                        )
                    }
                }

                // Semantic & testable nodes for each dot 0..8 (fixed LTR positions)
                for (i in 0..8) {
                    val center = dotCenter(i)
                    val topLeftX = (center.x - touchTargetPx / 2f).roundToInt()
                    val topLeftY = (center.y - touchTargetPx / 2f).roundToInt()
                    Box(
                        modifier = Modifier
                            .offset { IntOffset(topLeftX, topLeftY) }
                            .size(touchTargetDp)
                            .testTag("pattern_dot_$i")
                            .semantics {
                                contentDescription = "نقطة النقش $i"
                            }
                            .pointerInput(enabled, i) {
                                if (!enabled) return@pointerInput
                                detectTapGestures(
                                    onTap = {
                                        addDotWithIntermediate(i)
                                    }
                                )
                            }
                    )
                }
            }
        }
    }
}
