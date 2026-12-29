package com.example.cloud.lan

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * يستعيد تشغيل خادم المزامنة المحلية (Hub) بعد إعادة تشغيل الهاتف أو تحديث التطبيق.
 * إذا منعت قيود Android تشغيل Foreground Service من الخلفية، يعرض إشعاراً يدعو المستخدم للتشغيل.
 */
class LanHubBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) {
            return
        }
        val prefs = LanSyncPrefs(context)
        if (!prefs.hubModeEnabled) return

        val started = LanHubForegroundService.startSafe(context)
        if (!started) {
            LanHubForegroundService.postStartRequiredNotification(context)
        }
    }
}
