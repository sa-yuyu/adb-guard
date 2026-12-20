package com.adbguard.app

import android.app.Application
import com.adbguard.app.data.store.AppSettingsStore
import com.adbguard.app.root.RootDaemonBridge
import com.topjohnwu.superuser.Shell

class AdbGuardApp : Application() {

    lateinit var settingsStore: AppSettingsStore
        private set
    lateinit var daemonBridge: RootDaemonBridge
        private set

    override fun onCreate() {
        super.onCreate()
        instanceOrNull = this

        settingsStore = AppSettingsStore(this)
        daemonBridge = RootDaemonBridge(this, settingsStore)
    }

    companion object {
        init {
            Shell.enableVerboseLogging = BuildConfig.DEBUG
            Shell.setDefaultBuilder(
                Shell.Builder.create()
                    .setFlags(Shell.FLAG_MOUNT_MASTER)
                    .setTimeout(15)
            )
        }

        @Volatile
        var instanceOrNull: AdbGuardApp? = null
            private set

        val instance: AdbGuardApp
            get() = checkNotNull(instanceOrNull) { "AdbGuardApp not initialized" }
    }
}
