package com.nishith.usageguard

import android.app.Application
import dev.nishith.sentinel.sdk.Sentinel

class UsageGuardApp : Application() {
    override fun onCreate() {
        super.onCreate()
        // Crash, ANR, exit and uptime reporting to Sentinel, the developer's on-device monitor.
        // alwaysOn: the guard should never stop, so Sentinel tracks uptime and alerts when it does.
        // Sends nothing unless Sentinel (signed with the Sentinel key) is installed on this phone.
        Sentinel.init(this, Sentinel.Config(alwaysOn = true))
    }
}
