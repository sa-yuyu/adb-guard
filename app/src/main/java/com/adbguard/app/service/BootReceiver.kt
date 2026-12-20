package com.adbguard.app.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.adbguard.app.AdbGuardApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) {
            return
        }
        val app = AdbGuardApp.instance
        if (!app.settingsStore.config.value.startOnBoot) return

        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                app.daemonBridge.startGateway()
            } finally {
                pendingResult.finish()
            }
        }
    }
}
