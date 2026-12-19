package com.tdocs.gateway.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.tdocs.gateway.data.Config

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val config = Config(context)
        if (!config.autoStart || !config.desiredRunning) return
        try {
            GatewayService.start(context)
        } catch (_: Exception) {
        }
    }
}
