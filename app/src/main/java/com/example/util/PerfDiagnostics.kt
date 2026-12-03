package com.example.util

import android.app.Activity
import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.view.Window
import androidx.metrics.performance.FrameData
import androidx.metrics.performance.JankStats
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.lang.ref.WeakReference
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

data class ScreenPerfStats(
    val screenName: String,
    val totalFrames: Long = 0L,
    val slowFrames: Long = 0L,
    val totalDurationMs: Double = 0.0,
    val worstFrameMs: Double = 0.0
) {
    val avgFrameMs: Double
        get() = if (totalFrames > 0L) totalDurationMs / totalFrames.toDouble() else 0.0

    val slowPercent: Double
        get() = if (totalFrames > 0L) (slowFrames.toDouble() * 100.0) / totalFrames.toDouble() else 0.0
}

/**
 * Device-local frame/jank diagnostics collector powered by [JankStats].
 *
 * - Disabled by default (`perfDiagnosticsEnabled = false`).
 * - Stored in device-only [SharedPreferences] (`matgari_perf_diagnostics_prefs`),
 *   intentionally excluded from JSON backups/restores.
 * - Never collects any customer data, product data, or prices — only screen name and frame durations.
 */
object PerfDiagnostics {
    const val PREFS_NAME = "matgari_perf_diagnostics_prefs"
    const val KEY_PERF_DIAGNOSTICS_ENABLED = "perf_diagnostics_enabled"
    const val DEFAULT_EXPECTED_FRAME_MS = 16.6667 // 60Hz baseline
    const val SLOW_FRAME_MULTIPLIER = 1.5

    @Volatile
    private var appContextRef: Context? = null

    @Volatile
    private var cachedSp: SharedPreferences? = null

    private val _enabledState = MutableStateFlow(false)
    val enabledState: StateFlow<Boolean> = _enabledState.asStateFlow()

    @Volatile
    var currentScreenName: String = "الرئيسية"
        private set

    @Volatile
    private var currentExpectedFrameMs: Double = DEFAULT_EXPECTED_FRAME_MS

    private val statsByScreen = ConcurrentHashMap<String, ScreenPerfStats>()
    private val _statsFlow = MutableStateFlow<Map<String, ScreenPerfStats>>(emptyMap())
    val statsFlow: StateFlow<Map<String, ScreenPerfStats>> = _statsFlow.asStateFlow()

    private var activeWindowRef: WeakReference<Window>? = null
    private var jankStats: JankStats? = null

    private val frameListener = JankStats.OnFrameListener { frameData: FrameData ->
        if (!_enabledState.value) return@OnFrameListener
        val durationMs = frameData.frameDurationUiNanos.toDouble() / 1_000_000.0
        if (durationMs <= 0.0 || durationMs.isNaN()) return@OnFrameListener
        recordFrameSample(
            screenName = currentScreenName,
            frameDurationMs = durationMs,
            expectedFrameMs = currentExpectedFrameMs
        )
    }

    private fun prefs(context: Context): SharedPreferences {
        val existing = cachedSp
        if (existing != null) return existing
        val appCtx = context.applicationContext ?: context
        appContextRef = appCtx
        return appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).also {
            cachedSp = it
        }
    }

    fun init(context: Context) {
        val sp = prefs(context)
        val enabled = sp.getBoolean(KEY_PERF_DIAGNOSTICS_ENABLED, false)
        _enabledState.value = enabled
        syncJankStatsTracking()
    }

    fun isEnabled(context: Context? = null): Boolean {
        if (context != null && cachedSp == null) {
            init(context)
        }
        return _enabledState.value
    }

    fun setEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_PERF_DIAGNOSTICS_ENABLED, enabled).commit()
        _enabledState.value = enabled
        syncJankStatsTracking()
    }

    fun setCurrentScreen(screenName: String) {
        val clean = screenName.trim().ifBlank { "غير معروف" }
        currentScreenName = clean
    }

    fun updateExpectedRefreshRate(refreshRateHz: Float) {
        val validHz = refreshRateHz.takeIf { !it.isNaN() && it >= 30f } ?: 60f
        currentExpectedFrameMs = 1000.0 / validHz.toDouble()
    }

    fun attachToActivity(activity: Activity) {
        val window = activity.window ?: return
        activeWindowRef = WeakReference(window)
        val refreshRate = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                activity.display?.refreshRate ?: 60f
            } else {
                @Suppress("DEPRECATION")
                activity.windowManager.defaultDisplay?.refreshRate ?: 60f
            }
        } catch (_: Throwable) {
            60f
        }
        updateExpectedRefreshRate(refreshRate)
        syncJankStatsTracking()
    }

    fun detachFromActivity(activity: Activity) {
        val currentWin = activeWindowRef?.get()
        if (currentWin == null || currentWin === activity.window) {
            try {
                jankStats?.isTrackingEnabled = false
            } catch (_: Throwable) {
            }
            jankStats = null
            activeWindowRef = null
        }
    }

    private fun syncJankStatsTracking() {
        val enabled = _enabledState.value
        val window = activeWindowRef?.get()
        if (!enabled) {
            try {
                jankStats?.isTrackingEnabled = false
            } catch (_: Throwable) {
            }
            return
        }
        if (window != null) {
            val existing = jankStats
            if (existing == null) {
                try {
                    jankStats = JankStats.createAndTrack(window, frameListener).apply {
                        isTrackingEnabled = true
                    }
                } catch (_: Throwable) {
                }
            } else {
                try {
                    existing.isTrackingEnabled = true
                } catch (_: Throwable) {
                }
            }
        }
    }

    /**
     * Records a single frame duration sample for [screenName] ONLY when [enabledState] is true.
     * A frame is counted as slow when [frameDurationMs] > 1.5 * [expectedFrameMs].
     */
    fun recordFrameSample(
        screenName: String = currentScreenName,
        frameDurationMs: Double,
        expectedFrameMs: Double = currentExpectedFrameMs
    ) {
        if (!_enabledState.value) return
        if (frameDurationMs.isNaN() || frameDurationMs < 0.0) return
        val key = screenName.trim().ifBlank { "غير معروف" }
        val thresholdMs = expectedFrameMs.coerceAtLeast(1.0) * SLOW_FRAME_MULTIPLIER
        val isSlow = frameDurationMs > thresholdMs

        synchronized(statsByScreen) {
            val prev = statsByScreen[key] ?: ScreenPerfStats(screenName = key)
            val updated = prev.copy(
                totalFrames = prev.totalFrames + 1L,
                slowFrames = prev.slowFrames + if (isSlow) 1L else 0L,
                totalDurationMs = prev.totalDurationMs + frameDurationMs,
                worstFrameMs = maxOf(prev.worstFrameMs, frameDurationMs)
            )
            statsByScreen[key] = updated
            _statsFlow.value = statsByScreen.toMap()
        }
    }

    fun getStatsSnapshot(): List<ScreenPerfStats> {
        return statsByScreen.values.sortedByDescending { it.totalFrames }
    }

    fun resetStats() {
        synchronized(statsByScreen) {
            statsByScreen.clear()
            _statsFlow.value = emptyMap()
        }
    }

    fun clear(context: Context) {
        resetStats()
        prefs(context).edit().clear().commit()
        _enabledState.value = false
        syncJankStatsTracking()
    }

    fun clearIfInitialized() {
        resetStats()
        val ctx = appContextRef ?: return
        prefs(ctx).edit().clear().commit()
        _enabledState.value = false
        syncJankStatsTracking()
    }

    fun formatReportText(): String {
        val list = getStatsSnapshot()
        val sb = StringBuilder()
        sb.appendLine("تقرير تشخيص الأداء — متجري")
        sb.appendLine("الحالة: ${if (_enabledState.value) "مفعّل" else "معطّل"}")
        sb.appendLine(String.format(Locale.US, "زمن الإطار المتوقع: %.2f ms (العتبة البطيئة > %.2f ms)", currentExpectedFrameMs, currentExpectedFrameMs * SLOW_FRAME_MULTIPLIER))
        sb.appendLine("--------------------------------------------------")
        if (list.isEmpty()) {
            sb.appendLine("لا توجد قراءات مسجلة حتى الآن.")
        } else {
            for (item in list) {
                sb.appendLine(
                    String.format(
                        Locale.US,
                        "• %s | الإطارات: %d | البطيئة: %d (%.1f%%) | المتوسط: %.2f ms | الأسوأ: %.2f ms",
                        item.screenName,
                        item.totalFrames,
                        item.slowFrames,
                        item.slowPercent,
                        item.avgFrameMs,
                        item.worstFrameMs
                    )
                )
            }
        }
        return sb.toString().trim()
    }
}
