package com.example.apps

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import com.example.service.DetoxService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Restores everything the user left switched on after a reboot or an app
 * update: the root network whitelist and the detox guard service.
 */
class FirewallBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED &&
            intent.action != Intent.ACTION_MY_PACKAGE_REPLACED
        ) {
            return
        }

        val appContext = context.applicationContext
        restoreDetoxService(appContext)

        val pendingResult = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                val store = AppControlStore(appContext)
                if (!store.isFirewallEnabled()) return@launch

                val result = FirewallManager(appContext).applyWhitelist(
                    store.getNetworkWhitelist()
                )
                store.setLastFirewallStatus(result.message, !result.success)
                if (!result.success) {
                    Log.e(TAG, "Failed to restore firewall after boot: ${result.message}")
                }
            } finally {
                pendingResult.finish()
            }
        }
    }

    private fun restoreDetoxService(context: Context) {
        if (!DetoxService.isServiceEnabled(context)) return
        try {
            val intent = Intent(context, DetoxService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
            Log.d(TAG, "Detox guard service restored after boot/update")
        } catch (e: Exception) {
            // Some OEM ROMs refuse foreground service starts even from the
            // boot broadcast; the user can restart it from the main screen.
            Log.e(TAG, "Failed to restore detox guard service", e)
        }
    }

    private companion object {
        const val TAG = "FirewallBootReceiver"
    }
}
