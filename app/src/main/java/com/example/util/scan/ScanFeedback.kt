package com.example.util.scan

import android.content.Context
import android.media.AudioManager
import android.media.ToneGenerator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext

/**
 * Audio and haptic feedback controller for barcode scanning (camera, manual, and external HID).
 *
 * Uses a lazy [ToneGenerator] that is only instantiated when sound is enabled and a tone is played,
 * and properly released when the screen/dialog disposes.
 */
class ScanFeedback(
    private val context: Context,
    private val prefsProvider: (Context) -> PosPreferencesData = { PosPrefs.state.value },
    private val tonePlayerOverride: ((toneType: Int, durationMs: Int) -> Unit)? = null
) {
    private var toneGenerator: ToneGenerator? = null
    private var toneGeneratorInitFailed: Boolean = false

    var playedTonesCount: Int = 0
        private set

    var lastPlayedTone: Int? = null
        private set

    var performedHapticsCount: Int = 0
        private set

    private fun getOrCreateToneGenerator(): ToneGenerator? {
        if (toneGeneratorInitFailed) return null
        val existing = toneGenerator
        if (existing != null) return existing
        return try {
            ToneGenerator(AudioManager.STREAM_MUSIC, 85).also {
                toneGenerator = it
            }
        } catch (_: Throwable) {
            toneGeneratorInitFailed = true
            null
        }
    }

    /**
     * Plays a short success beep (`TONE_PROP_BEEP`) and light haptic feedback if enabled in [PosPrefs].
     */
    fun onScanSuccess(haptic: HapticFeedback? = null) {
        val prefs = prefsProvider(context)
        if (prefs.scannerSoundEnabled) {
            playToneInternal(ToneGenerator.TONE_PROP_BEEP, 120)
        }
        if (prefs.scannerVibrationEnabled && haptic != null) {
            try {
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                performedHapticsCount++
            } catch (_: Throwable) {
            }
        }
    }

    /**
     * Plays a distinct error tone (`TONE_PROP_NACK`) and haptic feedback if enabled in [PosPrefs].
     */
    fun onScanError(haptic: HapticFeedback? = null) {
        val prefs = prefsProvider(context)
        if (prefs.scannerSoundEnabled) {
            playToneInternal(ToneGenerator.TONE_PROP_NACK, 200)
        }
        if (prefs.scannerVibrationEnabled && haptic != null) {
            try {
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                performedHapticsCount++
            } catch (_: Throwable) {
            }
        }
    }

    private fun playToneInternal(toneType: Int, durationMs: Int) {
        playedTonesCount++
        lastPlayedTone = toneType
        val override = tonePlayerOverride
        if (override != null) {
            override(toneType, durationMs)
            return
        }
        try {
            getOrCreateToneGenerator()?.startTone(toneType, durationMs)
        } catch (_: Throwable) {
        }
    }

    fun release() {
        try {
            toneGenerator?.release()
        } catch (_: Throwable) {
        } finally {
            toneGenerator = null
        }
    }
}

@Composable
fun rememberScanFeedback(): ScanFeedback {
    val context = LocalContext.current
    val feedback = remember(context) { ScanFeedback(context.applicationContext ?: context) }
    DisposableEffect(feedback) {
        onDispose {
            feedback.release()
        }
    }
    return feedback
}
