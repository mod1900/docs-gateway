package com.tdocs.gateway.data

import com.tdocs.gateway.core.Credential
import com.tdocs.gateway.core.GatewayLog
import com.tdocs.gateway.core.J
import com.tdocs.gateway.core.QuotaSummary
import com.tdocs.gateway.core.Tdocs
import com.tdocs.gateway.core.Upstream
import com.tdocs.gateway.core.balanceTextOf
import com.tdocs.gateway.core.planFromUserInfoAndVipCenter
import com.tdocs.gateway.core.quotaWindowsOf
import com.tdocs.gateway.core.str
import com.tdocs.gateway.core.UpstreamException
import java.util.Collections

data class Profile(val uid: String, val nick: String, val plan: String)

object Api {
    fun profile(credential: Credential): Profile {
        // 与 Magpie 一致：账号校验只依赖 user_info。VIP/额度在落库后后台更新，
        // 不让无关接口阻塞登录完成。
        val userInfo = Upstream.userInfo(credential, readTimeoutMs = 15_000)
        val uid = userInfo.str("tinyid").trim().ifEmpty { userInfo.str("uid").trim() }
        if (uid.isEmpty()) throw UpstreamException("登录成功但没有读到账号 id（本地策略）", status = 502)
        val nick = userInfo.str("nick").trim()
        return Profile(uid, nick, planFromUserInfoAndVipCenter(userInfo, null))
    }

    fun quota(credential: Credential): QuotaSummary {
        val response = Upstream.postJson(Tdocs.AITOKEN_PATH, J.Obj(), credential)
        val payload = Upstream.checkJson(response)
        val vipCenter = try {
            Upstream.checkJson(Upstream.postJson(Tdocs.VIPCENTER_INFO_PATH, J.Obj(), credential))
        } catch (_: Exception) {
            null
        }
        val userInfo = try {
            Upstream.userInfo(credential)
        } catch (_: Exception) {
            null
        }
        return QuotaSummary(
            windows = quotaWindowsOf(payload),
            balanceText = balanceTextOf(payload),
            plan = planFromUserInfoAndVipCenter(userInfo, vipCenter),
        )
    }
}

class LogStore {
    private val entries = ArrayList<GatewayLog>()
    private val lock = Any()

    fun add(entry: GatewayLog, enabled: Boolean) {
        if (!enabled) return
        synchronized(lock) {
            entries.add(0, entry)
            while (entries.size > MAX_ENTRIES) entries.removeAt(entries.size - 1)
        }
    }

    fun snapshot(limit: Int = MAX_ENTRIES): List<GatewayLog> = synchronized(lock) {
        if (entries.size <= limit) entries.toList() else entries.subList(0, limit).toList()
    }

    fun clear() = synchronized(lock) { entries.clear() }

    companion object {
        const val MAX_ENTRIES = 300
    }
}

object GatewayRuntime {
    data class State(
        val running: Boolean = false,
        val port: Int = 0,
        val lan: Boolean = false,
        val startedAt: Long = 0,
        val lastError: String = "",
        val version: String = "",
    )

    @Volatile
    var state: State = State()

    @Volatile
    var engine: com.tdocs.gateway.core.Engine? = null

    val logs = LogStore()

    private val listeners = Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap<(State) -> Unit, Boolean>())

    fun attachEngine(engine: com.tdocs.gateway.core.Engine) {
        this.engine = engine
    }

    fun detachEngine() {
        engine = null
    }

    fun publish(next: State) {
        state = next
        for (listener in listeners) {
            try {
                listener(next)
            } catch (_: Exception) {
            }
        }
    }

    fun addListener(listener: (State) -> Unit) {
        listeners.add(listener)
    }

    fun removeListener(listener: (State) -> Unit) {
        listeners.remove(listener)
    }
}
