package com.tdocs.gateway

import android.app.Application
import com.tdocs.gateway.data.AppUpdater

class GatewayApp : Application() {
    override fun onCreate() {
        super.onCreate()
        AppUpdater.init(this)
    }
}