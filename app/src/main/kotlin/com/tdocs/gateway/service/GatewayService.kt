package com.tdocs.gateway.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import com.tdocs.gateway.BuildConfig
import com.tdocs.gateway.MainActivity
import com.tdocs.gateway.R
import com.tdocs.gateway.core.Engine
import com.tdocs.gateway.core.EngineConfig
import com.tdocs.gateway.core.Tdocs
import com.tdocs.gateway.data.AccountStore
import com.tdocs.gateway.data.Config
import com.tdocs.gateway.data.GatewayRuntime
import com.tdocs.gateway.http.GatewayHttp
import com.tdocs.gateway.http.HttpServer
import java.io.IOException

class GatewayService : Service() {
    private lateinit var config: Config
    private lateinit var accounts: AccountStore
    private var server: HttpServer? = null
    private var engine: Engine? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var startedAt = 0L

    override fun onCreate() {
        super.onCreate()
        config = Config(this)
        accounts = AccountStore(this)
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                config.desiredRunning = false
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_START -> config.desiredRunning = true
        }
        startForegroundCompat(buildNotification("正在启动…"))
        if (!config.desiredRunning) {
            stopSelf()
            return START_NOT_STICKY
        }
        startGateway()
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        stopGateway()
        super.onDestroy()
    }

    private fun startGateway() {
        if (server != null) return
        val started = System.currentTimeMillis()
        val port = config.port
        val lan = config.lanAccess
        val engineConfig = EngineConfig().apply {
            idleTimeoutMs = config.idleTimeoutSec * 1000
            continueSingleMessage = config.continueConversation
        }
        val builtEngine = Engine(
            config = engineConfig,
            credentialProvider = { hint ->
                accounts.resolve(hint)?.takeIf { !it.expired }?.credential()
            },
            onLog = { log -> GatewayRuntime.logs.add(log, config.recordLogs) },
            onSignInExpired = { uid ->
                // 只标记本次真正失败的那个账号：请求可能通过 x-tdocs-account 指定了别的账号。
                val target = accounts.findByIdentity(uid) ?: accounts.active()
                target?.let { accounts.markExpired(it.id) }
                updateNotification("登录已失效，请重新登录")
            },
        )
        engine = builtEngine
        GatewayRuntime.attachEngine(builtEngine)
        startedAt = started
        val gatewayHttp = GatewayHttp(
            engineProvider = { GatewayRuntime.engine },
            apiKeyProvider = { config.apiKey },
            version = BuildConfig.VERSION_NAME,
            startedAt = started,
            portProvider = { server?.boundPort ?: port },
            lanProvider = { config.lanAccess },
        )
        val builtServer = HttpServer(port, lan, gatewayHttp::handle)
        try {
            builtServer.start()
        } catch (error: IOException) {
            builtServer.stop()
            engine = null
            GatewayRuntime.detachEngine()
            config.desiredRunning = false
            GatewayRuntime.publish(
                GatewayRuntime.State(
                    running = false,
                    port = port,
                    lan = lan,
                    startedAt = 0,
                    lastError = "端口 $port 启动失败：${error.message ?: "被占用"}",
                    version = BuildConfig.VERSION_NAME,
                ),
            )
            updateNotification("启动失败：端口 $port 被占用")
            stopSelf()
            return
        }
        server = builtServer
        acquireLocks()
        GatewayRuntime.publish(
            GatewayRuntime.State(
                running = true,
                port = builtServer.boundPort,
                lan = lan,
                startedAt = started,
                lastError = "",
                version = BuildConfig.VERSION_NAME,
            ),
        )
        updateNotification("${if (lan) "0.0.0.0" else "127.0.0.1"}:${builtServer.boundPort} · 运行中")
    }

    private fun stopGateway() {
        server?.stop()
        server = null
        engine?.shutdown()
        engine = null
        GatewayRuntime.detachEngine()
        releaseLocks()
        if (GatewayRuntime.state.running) {
            GatewayRuntime.publish(
                GatewayRuntime.State(
                    running = false,
                    port = GatewayRuntime.state.port,
                    lan = GatewayRuntime.state.lan,
                    startedAt = 0,
                    lastError = "",
                    version = BuildConfig.VERSION_NAME,
                ),
            )
        }
        try {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } catch (_: Exception) {
        }
    }

    private fun acquireLocks() {
        if (!config.keepAwake) return
        try {
            val power = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "DocsGateway::gateway").apply {
                setReferenceCounted(false)
                acquire()
            }
            val wifi = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            wifiLock = wifi.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "DocsGateway::wifi").apply {
                setReferenceCounted(false)
                acquire()
            }
        } catch (_: Exception) {
        }
    }

    private fun releaseLocks() {
        try {
            wakeLock?.takeIf { it.isHeld }?.release()
        } catch (_: Exception) {
        }
        wakeLock = null
        try {
            wifiLock?.takeIf { it.isHeld }?.release()
        } catch (_: Exception) {
        }
        wifiLock = null
    }

    private fun createChannel() {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(CHANNEL_ID, "网关运行状态", NotificationManager.IMPORTANCE_LOW).apply {
            description = "显示网关监听地址和运行状态"
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(text: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, GatewayService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_gateway)
            .setContentTitle("文档网关")
            .setContentText(text)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_SERVICE)
            .addAction(
                Notification.Action.Builder(
                    R.drawable.ic_stat_gateway,
                    "停止",
                    stopIntent,
                ).build(),
            )
            .build()
    }

    private fun updateNotification(text: String) {
        try {
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.notify(NOTIFICATION_ID, buildNotification(text))
        } catch (_: Exception) {
        }
    }

    private fun startForegroundCompat(notification: Notification) {
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    companion object {
        const val ACTION_START = "com.tdocs.gateway.action.START"
        const val ACTION_STOP = "com.tdocs.gateway.action.STOP"
        private const val CHANNEL_ID = "docs_gateway_status"
        private const val NOTIFICATION_ID = 1001

        fun start(context: Context) {
            Config(context).desiredRunning = true
            val intent = Intent(context, GatewayService::class.java).setAction(ACTION_START)
            if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent) else context.startService(intent)
        }

        fun stop(context: Context) {
            Config(context).desiredRunning = false
            context.stopService(Intent(context, GatewayService::class.java))
        }
    }
}
