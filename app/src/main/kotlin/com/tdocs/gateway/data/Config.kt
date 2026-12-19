package com.tdocs.gateway.data

import android.content.Context
import com.tdocs.gateway.core.randomHex

class Config(context: Context) {
    private val prefs = context.getSharedPreferences("docs_gateway_settings", Context.MODE_PRIVATE)

    init {
        if (!prefs.contains(KEY_API_KEY)) {
            prefs.edit()
                .putInt(KEY_PORT, 8787)
                .putBoolean(KEY_LAN, false)
                .putString(KEY_API_KEY, "sk-" + randomHex(16))
                .putBoolean(KEY_AUTO_START, false)
                .putBoolean(KEY_KEEP_AWAKE, true)
                .putInt(KEY_IDLE, 60)
                .putBoolean(KEY_RECORD_LOGS, true)
                .apply()
        }
    }

    var port: Int
        get() = prefs.getInt(KEY_PORT, 8787).coerceIn(1024, 65535)
        set(value) = prefs.edit().putInt(KEY_PORT, value.coerceIn(1024, 65535)).apply()

    var lanAccess: Boolean
        get() = prefs.getBoolean(KEY_LAN, false)
        set(value) = prefs.edit().putBoolean(KEY_LAN, value).apply()

    var apiKey: String
        get() = prefs.getString(KEY_API_KEY, "").orEmpty()
        set(value) = prefs.edit().putString(KEY_API_KEY, value.trim()).apply()

    var autoStart: Boolean
        get() = prefs.getBoolean(KEY_AUTO_START, false)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_START, value).apply()

    var keepAwake: Boolean
        get() = prefs.getBoolean(KEY_KEEP_AWAKE, true)
        set(value) = prefs.edit().putBoolean(KEY_KEEP_AWAKE, value).apply()

    var idleTimeoutSec: Int
        get() = prefs.getInt(KEY_IDLE, 60).coerceIn(30, 180)
        set(value) = prefs.edit().putInt(KEY_IDLE, value.coerceIn(30, 180)).apply()

    /** 无会话 ID 的单条消息延续上一对话，避免本地工具每条消息都新建上游会话。 */
    var continueConversation: Boolean
        get() = prefs.getBoolean(KEY_CONTINUE, true)
        set(value) = prefs.edit().putBoolean(KEY_CONTINUE, value).apply()

    var recordLogs: Boolean
        get() = prefs.getBoolean(KEY_RECORD_LOGS, true)
        set(value) = prefs.edit().putBoolean(KEY_RECORD_LOGS, value).apply()

    var desiredRunning: Boolean
        get() = prefs.getBoolean(KEY_DESIRED, false)
        set(value) = prefs.edit().putBoolean(KEY_DESIRED, value).apply()

    fun regenerateApiKey(): String {
        val key = "sk-" + randomHex(16)
        apiKey = key
        return key
    }

    fun baseUrl(lan: Boolean = lanAccess): String {
        val host = if (lan) "0.0.0.0" else "127.0.0.1"
        return "http://$host:$port/v1"
    }

    companion object {
        private const val KEY_PORT = "port"
        private const val KEY_LAN = "lan"
        private const val KEY_API_KEY = "api_key"
        private const val KEY_AUTO_START = "auto_start"
        private const val KEY_KEEP_AWAKE = "keep_awake"
        private const val KEY_IDLE = "idle_timeout"
        private const val KEY_RECORD_LOGS = "record_logs"
        private const val KEY_CONTINUE = "continue_conversation"
        private const val KEY_DESIRED = "desired_running"
    }
}
