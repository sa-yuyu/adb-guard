package com.adbguard.app.root

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import com.adbguard.app.AdbGuardApp
import com.adbguard.app.service.GatewayNotificationHelper

/**
 * Unexported ContentProvider used by the uid 0 root daemon to:
 * 1. Push its IBinder directly to the UI process via synchronous Binder IPC (~1ms), bypassing BroadcastQueue.
 * 2. Show/update/cancel the ongoing wireless ADB status notification even when the UI Activity is closed.
 */
class DirectBinderProvider : ContentProvider() {

    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        val ctx = context?.applicationContext ?: return null
        return when (method) {
            METHOD_DELIVER_BINDER -> {
                val rawBinder = extras?.getBinder(DirectHandshake.EXTRA_BINDER) ?: return null
                val app = AdbGuardApp.instanceOrNull ?: return null
                app.daemonBridge.onDirectBinderDelivered(rawBinder, arg)
                Bundle().apply { putBoolean("ok", true) }
            }

            METHOD_SYNC_NOTIFICATION -> {
                val running = extras?.getBoolean(EXTRA_RUNNING, false) == true
                if (running) {
                    val port = extras?.getInt(EXTRA_LISTEN_PORT, 5555) ?: 5555
                    val ip = extras?.getString(EXTRA_PRIMARY_IP)
                    val onlineCount = extras?.getInt(EXTRA_ONLINE_COUNT, 0) ?: 0
                    GatewayNotificationHelper.showRunning(ctx, port, ip, onlineCount)
                } else {
                    GatewayNotificationHelper.cancel(ctx)
                }
                Bundle().apply { putBoolean("ok", true) }
            }

            else -> null
        }
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor? = null

    override fun getType(uri: Uri): String? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?
    ): Int = 0

    companion object {
        const val AUTHORITY = "com.adbguard.app.direct_binder"
        const val METHOD_DELIVER_BINDER = "deliver_binder"
        const val METHOD_SYNC_NOTIFICATION = "sync_notification"

        const val EXTRA_RUNNING = "running"
        const val EXTRA_LISTEN_PORT = "listen_port"
        const val EXTRA_PRIMARY_IP = "primary_ip"
        const val EXTRA_ONLINE_COUNT = "online_count"
    }
}
