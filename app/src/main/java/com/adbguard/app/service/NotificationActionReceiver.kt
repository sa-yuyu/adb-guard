package com.adbguard.app.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.adbguard.app.AdbGuardApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class NotificationActionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != ACTION_STOP_GATEWAY) return
        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                AdbGuardApp.instanceOrNull?.daemonBridge?.stopGateway()
                GatewayNotificationHelper.cancel(context.applicationContext)
            } finally {
                pendingResult.finish()
            }
        }
    }

    companion object {
        const val ACTION_STOP_GATEWAY = "com.adbguard.app.action.NOTIFICATION_STOP_GATEWAY"
    }
}
