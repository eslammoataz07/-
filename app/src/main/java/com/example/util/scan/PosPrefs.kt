package com.example.util.scan

import android.content.Context
import android.content.SharedPreferences
import com.example.util.pos.HeldSalesStore
import java.lang.ref.WeakReference
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Device-specific POS & barcode scanner preferences stored locally on the device
 * (via SharedPreferences) and intentionally excluded from JSON cloud/local backups.
 * Cleared automatically when store operational data is wiped.
 */
data class PosPreferencesData(
    val scannerSoundEnabled: Boolean = true,
    val scannerVibrationEnabled: Boolean = true,
    val externalScannerEnabled: Boolean = true,
    val cashierModeEnabled: Boolean = false
)

object PosPrefs {
    private const val PREFS_NAME = "matgari_pos_prefs"

    private const val KEY_SCANNER_SOUND_ENABLED = "scanner_sound_enabled"
    private const val KEY_SCANNER_VIBRATION_ENABLED = "scanner_vibration_enabled"
    private const val KEY_EXTERNAL_SCANNER_ENABLED = "external_scanner_enabled"
    private const val KEY_CASHIER_MODE_ENABLED = "cashier_mode_enabled"

    @Volatile
    private var cachedAppContextRef: WeakReference<Context>? = null

    @Volatile
    private var cachedSp: SharedPreferences? = null

    private val _state = MutableStateFlow(PosPreferencesData())
    val state: StateFlow<PosPreferencesData> = _state.asStateFlow()

    fun init(context: Context) {
        val appCtx = context.applicationContext ?: context
        HeldSalesStore.init(appCtx)
        val sp = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        cachedAppContextRef = WeakReference(appCtx)
        cachedSp = sp
        _state.value = readFromSp(sp)
    }

    private fun prefs(context: Context): SharedPreferences {
        val appCtx = context.applicationContext ?: context
        val existing = cachedSp
        if (existing != null && cachedAppContextRef?.get() === appCtx) return existing
        HeldSalesStore.init(appCtx)
        return appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).also {
            cachedAppContextRef = WeakReference(appCtx)
            cachedSp = it
        }
    }

    private fun readFromSp(sp: SharedPreferences): PosPreferencesData {
        return PosPreferencesData(
            scannerSoundEnabled = sp.getBoolean(KEY_SCANNER_SOUND_ENABLED, true),
            scannerVibrationEnabled = sp.getBoolean(KEY_SCANNER_VIBRATION_ENABLED, true),
            externalScannerEnabled = sp.getBoolean(KEY_EXTERNAL_SCANNER_ENABLED, true),
            cashierModeEnabled = sp.getBoolean(KEY_CASHIER_MODE_ENABLED, false)
        )
    }

    fun load(context: Context): PosPreferencesData {
        val data = readFromSp(prefs(context))
        _state.value = data
        return data
    }

    fun save(context: Context, data: PosPreferencesData) {
        prefs(context).edit()
            .putBoolean(KEY_SCANNER_SOUND_ENABLED, data.scannerSoundEnabled)
            .putBoolean(KEY_SCANNER_VIBRATION_ENABLED, data.scannerVibrationEnabled)
            .putBoolean(KEY_EXTERNAL_SCANNER_ENABLED, data.externalScannerEnabled)
            .putBoolean(KEY_CASHIER_MODE_ENABLED, data.cashierModeEnabled)
            .apply()
        _state.value = data
    }

    fun update(context: Context, transform: (PosPreferencesData) -> PosPreferencesData): PosPreferencesData {
        val updated = transform(load(context))
        save(context, updated)
        return updated
    }

    fun setScannerSoundEnabled(context: Context, enabled: Boolean): PosPreferencesData =
        update(context) { it.copy(scannerSoundEnabled = enabled) }

    fun setScannerVibrationEnabled(context: Context, enabled: Boolean): PosPreferencesData =
        update(context) { it.copy(scannerVibrationEnabled = enabled) }

    fun setExternalScannerEnabled(context: Context, enabled: Boolean): PosPreferencesData =
        update(context) { it.copy(externalScannerEnabled = enabled) }

    fun setCashierModeEnabled(context: Context, enabled: Boolean): PosPreferencesData =
        update(context) { it.copy(cashierModeEnabled = enabled) }

    fun clear(context: Context) {
        prefs(context).edit().clear().apply()
        HeldSalesStore.clear(context)
        _state.value = PosPreferencesData()
    }

    fun clearIfInitialized() {
        val sp = cachedSp ?: return
        sp.edit().clear().apply()
        HeldSalesStore.clearIfInitialized()
        _state.value = PosPreferencesData()
    }
}
