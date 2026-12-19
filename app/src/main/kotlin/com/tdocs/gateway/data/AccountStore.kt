package com.tdocs.gateway.data

import android.content.Context
import com.tdocs.gateway.core.Credential
import com.tdocs.gateway.core.J
import com.tdocs.gateway.core.JsonParser
import com.tdocs.gateway.core.QuotaSummary
import com.tdocs.gateway.core.QuotaWindow
import com.tdocs.gateway.core.arrayItems
import com.tdocs.gateway.core.asDoubleOrNull
import com.tdocs.gateway.core.asStringOrNull
import com.tdocs.gateway.core.field
import com.tdocs.gateway.core.jarr
import com.tdocs.gateway.core.jnum
import com.tdocs.gateway.core.jobj
import com.tdocs.gateway.core.jstr
import com.tdocs.gateway.core.str
import com.tdocs.gateway.core.stringHash

data class Account(
    val id: String,
    val name: String,
    val uid: String,
    val cookie: String,
    val uidKey: String,
    val utype: String,
    val plan: String = "",
    val balance: String = "",
    val quotaJson: String = "[]",
    val addedAt: Long = 0,
    val lastQuotaAt: Long = 0,
    val expired: Boolean = false,
) {
    fun credential(): Credential = Credential(cookie = cookie, uid = uid, uidKey = uidKey, utype = utype)

    fun quotaWindows(): List<QuotaWindow> = windowsFromJson(quotaJson)

    fun maskedUid(): String {
        if (uid.length <= 6) return uid
        return uid.substring(0, 3) + "…" + uid.substring(uid.length - 4)
    }
}

fun windowsToJson(windows: List<QuotaWindow>): String {
    val array = J.Arr()
    for (window in windows) {
        val item = jobj("name" to jstr(window.name))
        window.amount?.let { item.fields["amount"] = jnum(it) }
        window.limit?.let { item.fields["limit"] = jnum(it) }
        window.used?.let { item.fields["used"] = jnum(it) }
        window.marker?.let { item.fields["marker"] = jnum(it) }
        window.balance?.let { item.fields["balance"] = jnum(it) }
        window.balanceText?.let { item.fields["balanceText"] = jstr(it) }
        item.fields["unit"] = jstr(window.unit)
        array.items.add(item)
    }
    return array.toJson()
}

fun windowsFromJson(json: String?): List<QuotaWindow> {
    val parsed = JsonParser.parseOrNull(json.orEmpty()) ?: return emptyList()
    val result = ArrayList<QuotaWindow>()
    for (item in parsed.arrayItems()) {
        val name = item.str("name")
        if (name.isEmpty()) continue
        result.add(
            QuotaWindow(
                name = name,
                amount = item.field("amount").asDoubleOrNull(),
                limit = item.field("limit").asDoubleOrNull(),
                used = item.field("used").asDoubleOrNull(),
                marker = item.field("marker").asDoubleOrNull(),
                balance = item.field("balance").asDoubleOrNull(),
                balanceText = item.field("balanceText").asStringOrNull(),
                unit = item.str("unit").ifEmpty { "积分" },
            ),
        )
    }
    return result
}

class AccountStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("docs_gateway_accounts", Context.MODE_PRIVATE)
    private val lock = STORE_LOCK
    private var loadedRaw: String? = null
    private val accounts = ArrayList<Account>()

    /**
     * Activity、登录页和前台服务各自持有 AccountStore。不能只加载一次，否则登录页写入后，
     * 已启动的主页面/服务会永远读到自己的旧内存副本。每次访问都对比底层密文版本。
     */
    private fun ensureLoaded() {
        val raw = prefs.getString(KEY_ACCOUNTS, "").orEmpty()
        if (loadedRaw == raw) return
        loadedRaw = raw
        accounts.clear()
        val text = Vault.decrypt(raw)
        val payload = JsonParser.parseOrNull(text) ?: return
        for (item in payload.arrayItems()) {
            val id = item.str("id")
            val cookie = item.str("cookie")
            if (id.isEmpty() || cookie.isEmpty()) continue
            accounts.add(
                Account(
                    id = id,
                    name = item.str("name"),
                    uid = item.str("uid"),
                    cookie = cookie,
                    uidKey = item.str("uidKey"),
                    utype = item.str("utype"),
                    plan = item.str("plan"),
                    balance = item.str("balance"),
                    quotaJson = item.str("quotaJson").ifEmpty { "[]" },
                    addedAt = item.field("addedAt").asDoubleOrNull()?.toLong() ?: 0,
                    lastQuotaAt = item.field("lastQuotaAt").asDoubleOrNull()?.toLong() ?: 0,
                    expired = item.field("expired")?.asStringOrNull() == "true",
                ),
            )
        }
    }

    private fun persistLocked() {
        val array = J.Arr()
        for (account in accounts) {
            array.items.add(
                jobj(
                    "id" to jstr(account.id),
                    "name" to jstr(account.name),
                    "uid" to jstr(account.uid),
                    "cookie" to jstr(account.cookie),
                    "uidKey" to jstr(account.uidKey),
                    "utype" to jstr(account.utype),
                    "plan" to jstr(account.plan),
                    "balance" to jstr(account.balance),
                    "quotaJson" to jstr(account.quotaJson),
                    "addedAt" to jnum(account.addedAt),
                    "lastQuotaAt" to jnum(account.lastQuotaAt),
                    "expired" to jstr(if (account.expired) "true" else "false"),
                ),
            )
        }
        val raw = Vault.encrypt(array.toJson())
        prefs.edit().putString(KEY_ACCOUNTS, raw).apply()
        loadedRaw = raw
    }

    fun all(): List<Account> = synchronized(lock) {
        ensureLoaded()
        accounts.toList()
    }

    fun find(id: String): Account? = synchronized(lock) {
        ensureLoaded()
        accounts.firstOrNull { it.id == id }
    }

    fun findByIdentity(uid: String): Account? = synchronized(lock) {
        ensureLoaded()
        accounts.firstOrNull { it.uid == uid }
    }

    fun active(): Account? = synchronized(lock) {
        ensureLoaded()
        val id = prefs.getString(KEY_ACTIVE, "").orEmpty()
        accounts.firstOrNull { it.id == id } ?: accounts.firstOrNull()
    }

    /** 当前账号失效时自动退到下一个可用账号，避免多账号只存着却不能用。 */
    fun usable(): Account? = synchronized(lock) {
        ensureLoaded()
        val id = prefs.getString(KEY_ACTIVE, "").orEmpty()
        accounts.firstOrNull { it.id == id && !it.expired }
            ?: accounts.firstOrNull { !it.expired }
    }

    /**
     * 按请求指定的账号解析：支持账号 id、UID、昵称（含前缀）。未指定或匹配不到时回退可用账号。
     */
    fun resolve(hint: String?): Account? = synchronized(lock) {
        ensureLoaded()
        val key = hint?.trim().orEmpty()
        if (key.isEmpty()) return usable()
        val exact = accounts.firstOrNull { it.id == key || it.uid == key || it.name == key }
        val prefix = exact ?: accounts.firstOrNull {
            it.name.startsWith(key, ignoreCase = true) || it.uid.startsWith(key)
        }
        (prefix ?: usable())?.let { if (it.expired) accounts.firstOrNull { account -> !account.expired } else it }
    }

    fun activeId(): String = synchronized(lock) {
        ensureLoaded()
        val id = prefs.getString(KEY_ACTIVE, "").orEmpty()
        if (accounts.any { it.id == id }) id else accounts.firstOrNull()?.id.orEmpty()
    }

    fun setActive(id: String): Boolean = synchronized(lock) {
        ensureLoaded()
        if (accounts.none { it.id == id }) return false
        prefs.edit().putString(KEY_ACTIVE, id).apply()
        true
    }

    fun addOrUpdate(name: String, credential: Credential): Account = synchronized(lock) {
        ensureLoaded()
        val uid = credential.uid
        val id = if (uid.isNotEmpty()) "tdocs-" + stringHash("tdocs", uid).take(16) else "tdocs-" + stringHash(credential.cookie).take(16)
        val existingIndex = accounts.indexOfFirst { it.id == id || (uid.isNotEmpty() && it.uid == uid) }
        val now = System.currentTimeMillis()
        val account = if (existingIndex >= 0) {
            val old = accounts[existingIndex]
            old.copy(
                name = name.ifBlank { old.name },
                cookie = credential.cookie,
                uidKey = credential.uidKey,
                utype = credential.utype,
                uid = uid.ifEmpty { old.uid },
                expired = false,
                addedAt = old.addedAt,
            ).also { accounts[existingIndex] = it }
        } else {
            Account(
                id = id,
                name = name.ifBlank { uid.ifEmpty { "腾讯文档账号" } },
                uid = uid,
                cookie = credential.cookie,
                uidKey = credential.uidKey,
                utype = credential.utype,
                addedAt = now,
            ).also { accounts.add(it) }
        }
        if (prefs.getString(KEY_ACTIVE, "").isNullOrEmpty()) {
            prefs.edit().putString(KEY_ACTIVE, account.id).apply()
        }
        persistLocked()
        account
    }

    fun updateQuota(id: String, summary: QuotaSummary): Account? = synchronized(lock) {
        ensureLoaded()
        val index = accounts.indexOfFirst { it.id == id }
        if (index < 0) return null
        val updated = accounts[index].copy(
            plan = summary.plan,
            balance = summary.balanceText,
            quotaJson = windowsToJson(summary.windows),
            lastQuotaAt = System.currentTimeMillis(),
            expired = false,
        )
        accounts[index] = updated
        persistLocked()
        updated
    }

    fun markExpired(id: String) = synchronized(lock) {
        ensureLoaded()
        val index = accounts.indexOfFirst { it.id == id }
        if (index < 0) return
        if (!accounts[index].expired) {
            accounts[index] = accounts[index].copy(expired = true)
            persistLocked()
        }
    }

    fun rename(id: String, name: String) = synchronized(lock) {
        ensureLoaded()
        val index = accounts.indexOfFirst { it.id == id }
        if (index < 0) return
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return
        accounts[index] = accounts[index].copy(name = trimmed)
        persistLocked()
    }

    fun remove(id: String): Boolean = synchronized(lock) {
        ensureLoaded()
        val index = accounts.indexOfFirst { it.id == id }
        if (index < 0) return false
        accounts.removeAt(index)
        if (prefs.getString(KEY_ACTIVE, "").orEmpty() == id) {
            prefs.edit().putString(KEY_ACTIVE, accounts.firstOrNull()?.id.orEmpty()).apply()
        }
        persistLocked()
        true
    }

    fun exportJson(): String {
        val tdocs = J.Obj()
        synchronized(lock) {
            ensureLoaded()
            for (account in accounts) {
                var key = account.name.ifBlank { account.uid.ifBlank { account.id } }
                if (tdocs.fields.containsKey(key)) key = key + " #" + account.id.takeLast(4)
                val access = jobj(
                    "cookie" to jstr(account.cookie),
                    "uid" to jstr(account.uid),
                    "uidKey" to jstr(account.uidKey),
                    "utype" to jstr(account.utype),
                ).toJson()
                tdocs.fields[key] = jobj(
                    "type" to jstr("oauth"),
                    "access" to jstr(access),
                    "refresh" to jstr(""),
                    "expires" to jnum(0),
                    "accountId" to jstr(account.name.ifBlank { account.uid }),
                    "uid" to jstr(account.uid),
                )
            }
        }
        return jobj("tdocs" to tdocs).toJson()
    }

    fun importJson(text: String): Int {
        val root = JsonParser.parseOrNull(text) ?: throw IllegalArgumentException("不是合法 JSON")
        val entries = ArrayList<Triple<String, String, String>>()
        val tdocs = root.field("tdocs") as? J.Obj
        if (tdocs != null) {
            for ((key, value) in tdocs.fields) {
                val accessRaw = value.field("access").asStringOrNull()
                val access = accessRaw?.let { JsonParser.parseOrNull(it) }
                val cookie = access?.str("cookie").orEmpty().ifEmpty { value.str("cookie") }
                if (cookie.isEmpty()) continue
                val uid = access?.str("uid").orEmpty().ifEmpty { value.str("uid") }
                val name = value.str("accountId").ifEmpty { key }
                entries.add(Triple(name, cookie, uid))
            }
        } else if (root is J.Obj && root.str("cookie").isNotEmpty()) {
            entries.add(
                Triple(
                    root.str("accountId").ifEmpty { "导入账号" },
                    root.str("cookie"),
                    root.str("uid"),
                ),
            )
        }
        if (entries.isEmpty()) throw IllegalArgumentException("没有找到可导入的账号")
        var count = 0
        for ((name, cookie, uid) in entries) {
            val credential = com.tdocs.gateway.core.credentialOfCookieString(cookie)
            addOrUpdate(name, credential.copy(uid = uid.ifEmpty { credential.uid }))
            count += 1
        }
        return count
    }

    companion object {
        private val STORE_LOCK = Any()
        private const val KEY_ACCOUNTS = "accounts_v2"
        private const val KEY_ACTIVE = "active_id"
    }
}
