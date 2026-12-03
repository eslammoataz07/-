package com.example.util

import android.app.Activity
import android.content.Context
import android.os.Build
import android.view.Display
import kotlin.math.abs
import kotlin.math.roundToInt

data class ModeInfo(
    val modeId: Int,
    val physicalWidth: Int,
    val physicalHeight: Int,
    val refreshRate: Float
)

object DisplayRefreshRateHelper {
    const val PREFS_NAME = "matgari_display_prefs"
    const val KEY_HIGH_REFRESH_RATE = "high_refresh_rate"

    @Volatile
    private var cachedPrefs: android.content.SharedPreferences? = null

    @Volatile
    private var cachedEnabled: Boolean? = null

    private fun prefs(context: Context): android.content.SharedPreferences {
        val existing = cachedPrefs
        if (existing != null) return existing
        val appCtx = context.applicationContext ?: context
        return appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).also {
            cachedPrefs = it
        }
    }

    fun init(context: Context) {
        cachedEnabled = prefs(context).getBoolean(KEY_HIGH_REFRESH_RATE, true)
    }

    fun isHighRefreshRateEnabled(context: Context): Boolean {
        val cached = cachedEnabled
        if (cached != null) return cached
        return prefs(context).getBoolean(KEY_HIGH_REFRESH_RATE, true).also {
            cachedEnabled = it
        }
    }

    fun setHighRefreshRateEnabled(context: Context, enabled: Boolean) {
        cachedEnabled = enabled
        prefs(context).edit().putBoolean(KEY_HIGH_REFRESH_RATE, enabled).apply()
    }
}

/**
 * Pure function to pick the display mode with highest refresh rate among modes
 * having the exact physical dimensions as the current mode.
 * In case of ties, picks the mode closest to the current mode's refresh rate.
 */
fun pickBestDisplayMode(current: ModeInfo, all: List<ModeInfo>): ModeInfo {
    val sameResolution = all.filter {
        it.physicalWidth == current.physicalWidth && it.physicalHeight == current.physicalHeight
    }
    if (sameResolution.isEmpty()) return current

    val maxRate = sameResolution.maxOfOrNull { it.refreshRate } ?: return current
    val candidates = sameResolution.filter { it.refreshRate == maxRate }
    if (candidates.size == 1) return candidates.first()

    return candidates.minByOrNull { abs(it.refreshRate - current.refreshRate) } ?: candidates.first()
}

@Suppress("DEPRECATION")
private fun getDisplayCompat(activity: Activity): Display? {
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        try {
            activity.display ?: activity.windowManager.defaultDisplay
        } catch (e: Throwable) {
            activity.windowManager.defaultDisplay
        }
    } else {
        activity.windowManager.defaultDisplay
    }
}

@Suppress("DEPRECATION")
fun getDisplayModes(activity: Activity): Pair<ModeInfo, List<ModeInfo>> {
    val display = getDisplayCompat(activity)
    if (display == null) {
        val fallback = ModeInfo(0, 1080, 1920, 60f)
        return fallback to listOf(fallback)
    }

    val currentMode: ModeInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
        val m = display.mode
        ModeInfo(m.modeId, m.physicalWidth, m.physicalHeight, m.refreshRate)
    } else {
        ModeInfo(0, display.width, display.height, display.refreshRate)
    }

    val supportedModes: List<ModeInfo> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
        display.supportedModes?.map {
            ModeInfo(it.modeId, it.physicalWidth, it.physicalHeight, it.refreshRate)
        }?.takeIf { it.isNotEmpty() } ?: listOf(currentMode)
    } else {
        listOf(currentMode)
    }

    return currentMode to supportedModes
}

fun applyPreferredRefreshRate(activity: Activity, enabled: Boolean) {
    val window = activity.window ?: return
    val params = window.attributes ?: return

    if (enabled) {
        val (currentMode, allModes) = getDisplayModes(activity)
        val best = pickBestDisplayMode(currentMode, allModes)
        params.preferredDisplayModeId = best.modeId
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            params.preferredRefreshRate = best.refreshRate
        }
    } else {
        params.preferredDisplayModeId = 0
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            params.preferredRefreshRate = 0f
        }
    }

    window.attributes = params
}
