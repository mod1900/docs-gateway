package com.tdocs.gateway.core

data class QuotaWindow(
    val name: String,
    val amount: Double? = null,
    val limit: Double? = null,
    val used: Double? = null,
    val marker: Double? = null,
    val balance: Double? = null,
    val balanceText: String? = null,
    val unit: String = "积分",
)

data class QuotaSummary(
    val windows: List<QuotaWindow>,
    val balanceText: String,
    val plan: String,
)

private val POOL_WINDOWS = listOf(
    "documentIdentity" to "会员积分",
    "documentPurchased" to "扩容包积分",
    "documentTask" to "任务积分",
)

private val PLAN_BY_VIP_LEVEL = mapOf(
    1 to "免费版",
    2 to "文档会员",
    3 to "文档超级会员",
    4 to "文档超级会员Plus",
    5 to "不可用",
)

fun creditTextOf(value: J?): String {
    val text = value.asStringOrNull()?.trim().orEmpty()
    if (text.isEmpty()) return ""
    return if (text.endsWith("积分")) text.dropLast(2).trim() else text
}

fun numericOf(value: J?): Double? {
    val raw = value.asDoubleOrNull()
    if (raw != null) return if (raw.isFinite()) raw else null
    val text = value.asStringOrNull()?.trim()?.replace(Regex("[\\s,，_¥$€£]"), "").orEmpty()
    if (text.isEmpty()) return null
    val match = Regex("^(-?\\d+(?:\\.\\d+)?(?:[eE][+-]?\\d+)?)([kKmM])?$").find(text) ?: return null
    val base = match.groupValues[1].toDoubleOrNull() ?: return null
    if (!base.isFinite()) return null
    return when (match.groupValues[2].lowercase()) {
        "k" -> base * 1024
        "m" -> base * 1024 * 1024
        else -> base
    }
}

private fun numericOfText(text: String): Double? = numericOf(J.Str(text))

private fun balanceWindowOf(name: String, balanceText: String): QuotaWindow? {
    val text = creditTextOf(J.Str(balanceText))
    if (text.isEmpty()) return null
    val balance = numericOfText(text) ?: return null
    if (balance <= 0) return null
    return QuotaWindow(name = name, balance = balance, balanceText = text)
}

private fun barWindowOf(name: String, remainingText: String, grantText: String): QuotaWindow? {
    val limit = numericOfText(creditTextOf(J.Str(grantText))) ?: return null
    val remaining = numericOfText(creditTextOf(J.Str(remainingText))) ?: return null
    if (limit <= 0) return null
    val amount = maxOf(0.0, limit - remaining)
    val used = Math.round((amount / limit) * 10000.0) / 100.0
    val window = QuotaWindow(name = name, amount = amount, limit = limit, used = used)
    return if (used > 0) window.copy(marker = used) else window
}

private fun poolWindowOf(name: String, pool: J?): QuotaWindow? {
    if (pool !is J.Obj) return null
    val remainingDisplay = pool.field("remainingDisplay").asStringOrNull().orEmpty()
    val grantDisplay = pool.field("cycleGrantDisplay").asStringOrNull().orEmpty()
    return barWindowOf(name, remainingDisplay, grantDisplay) ?: balanceWindowOf(name, remainingDisplay)
}

fun quotaWindowsOf(payload: J): List<QuotaWindow> {
    val result = payload.field("result") as? J.Obj
        ?: throw UpstreamException("额度接口没有 result（本地策略）", status = 502)
    val windows = ArrayList<QuotaWindow>()
    for ((field, name) in POOL_WINDOWS) {
        poolWindowOf(name, result.field(field))?.let { windows.add(it) }
    }
    val groups = result.field("buddyOneResourceSummary")?.field("creditGroups") as? J.Arr
    if (groups != null) {
        for (group in groups.items) {
            val name = group.str("name").trim().ifEmpty { "Buddy One 积分" }
            val balance = group.str("cycleRemainCapacity")
            balanceWindowOf(name, balance)?.let { windows.add(it) }
        }
    }
    return windows
}

fun balanceTextOf(payload: J): String {
    val result = payload.field("result") as? J.Obj ?: return ""
    if (result.bool("combinedBalanceAvailable")) {
        val combined = creditTextOf(result.field("combinedRemainingDisplay"))
            .ifEmpty { creditTextOf(result.field("combinedRemaining")) }
        if (combined.isNotEmpty()) return combined
    }
    return creditTextOf(result.field("documentRemainingDisplay"))
}

fun planOf(vipLevel: Int?): String = PLAN_BY_VIP_LEVEL[vipLevel ?: -1] ?: ""

fun vipLevelOfUserInfo(payload: J?): Int? {
    val vip = payload.field("vip")
    if (vip is J.Str) {
        val parsed = JsonParser.parseOrNull(vip.value) as? J.Obj
        return parsed.field("vip_level").asIntOrNull()
    }
    if (vip is J.Obj) return vip.field("vip_level").asIntOrNull()
    return null
}

fun planFromUserInfoAndVipCenter(userInfoPayload: J?, vipCenterPayload: J?): String {
    val userPlan = planOf(vipLevelOfUserInfo(userInfoPayload))
    if (userPlan.isNotEmpty()) return userPlan
    val level = vipCenterPayload?.field("result")?.field("all")?.field("info")?.field("vip_level").asIntOrNull()
    return planOf(level)
}
