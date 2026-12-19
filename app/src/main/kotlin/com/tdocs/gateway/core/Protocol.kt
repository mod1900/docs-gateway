package com.tdocs.gateway.core

import java.security.SecureRandom

object Tdocs {
    const val BASE_URL = "https://docs.qq.com"
    const val USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/158.0.0.0 Safari/537.36"
    const val SESSION_HEADER = "x-tdocs-session"
    const val PROVIDER_NAME = "腾讯文档"
    const val WEBSITE = "https://docs.qq.com"

    const val CHAT_PATH = "$BASE_URL/api/v6/agentgateway/chat"
    const val CANCEL_PATH = "$BASE_URL/api/v6/agentgateway/cancel"
    const val AITOKEN_PATH = "$BASE_URL/v2/vipcenter/aitoken/get-v2"
    const val VIPCENTER_INFO_PATH = "$BASE_URL/api/vipcenter/info/all"
    const val USER_INFO_PATH = "$BASE_URL/cgi-bin/online_docs/user_info"
    const val IMAGE_UPLOAD_PATH = "$BASE_URL/v1/image/upload"

    const val LOGIN_URL = "$BASE_URL/desktop"

    const val CONNECT_TIMEOUT_MS = 15_000
    const val IDLE_TIMEOUT_MS = 60_000
}

data class Credential(
    val cookie: String,
    val uid: String = "",
    val uidKey: String = "",
    val utype: String = "",
)

data class BusinessError(
    val retcode: Int?,
    val status: Int,
    val message: String,
    val signIn: String = "",
)

class UpstreamException(
    message: String,
    val status: Int = 502,
    val retcode: Int? = null,
    val signIn: String = "",
) : Exception(message)

class ChatRequestException(message: String, val status: Int = 400) : Exception(message)

private val RETCODE_STATUS = mapOf(
    11007 to 400,
    12100 to 401,
    11510 to 404,
    11607 to 400,
)

private val RETCODE_TEXT = mapOf(
    11007 to "非法请求",
    12100 to "尚未登录",
    11510 to "runtime not found",
    11607 to "messages is required",
)

private val SIGN_IN_EXPIRED_RETCODES = setOf(12100)

private val secureRandom = SecureRandom()

fun randomHex(byteCount: Int): String {
    val bytes = ByteArray(byteCount)
    secureRandom.nextBytes(bytes)
    val sb = StringBuilder(byteCount * 2)
    for (b in bytes) {
        val v = b.toInt() and 0xFF
        if (v < 16) sb.append('0')
        sb.append(v.toString(16))
    }
    return sb.toString()
}

data class CookiePair(val name: String, val value: String)

fun parseCookiePairs(cookieString: String?): List<CookiePair> {
    if (cookieString.isNullOrBlank()) return emptyList()
    val pairs = ArrayList<CookiePair>()
    for (segment in cookieString.split(';')) {
        val trimmed = segment.trim()
        if (trimmed.isEmpty()) continue
        val cut = trimmed.indexOf('=')
        if (cut <= 0) continue
        val name = trimmed.substring(0, cut).trim()
        if (name.isEmpty()) continue
        pairs.add(CookiePair(name, trimmed.substring(cut + 1)))
    }
    return pairs
}

fun xsrfOfCookie(cookieString: String?): String {
    for (pair in parseCookiePairs(cookieString)) {
        if (pair.name == "TOK" && pair.value.isNotEmpty()) return pair.value
    }
    return ""
}

fun buildCookieHeader(cookieString: String?, tok: String): String {
    val names = HashSet<String>()
    val parts = ArrayList<String>()
    var tokWritten = false
    for (pair in parseCookiePairs(cookieString)) {
        if (pair.name == "TOK") {
            if (tokWritten) continue
            tokWritten = true
            parts.add("TOK=$tok")
            continue
        }
        if (!names.add(pair.name)) continue
        parts.add("${pair.name}=${pair.value}")
    }
    if (!tokWritten) parts.add("TOK=$tok")
    return parts.joinToString("; ")
}

/**
 * 合并 WebView CookieManager 与实际请求头里的 Cookie。
 * CookieManager 是登录态的权威来源；请求头只补回缺失项（例如 HttpOnly Cookie）。
 */
fun mergeCookieStrings(primary: String?, secondary: String?): String {
    val parts = ArrayList<String>()
    val names = HashSet<String>()
    val tok = xsrfOfCookie(primary).ifEmpty { xsrfOfCookie(secondary) }
    if (tok.isNotEmpty()) {
        parts.add("TOK=$tok")
        names.add("TOK")
    }
    for (pair in parseCookiePairs(primary) + parseCookiePairs(secondary)) {
        if (!names.add(pair.name)) continue
        parts.add("${pair.name}=${pair.value}")
    }
    return parts.joinToString("; ")
}

fun credentialOfCookieString(cookie: String): Credential {
    val values = HashMap<String, String>()
    for (pair in parseCookiePairs(cookie)) {
        if (!values.containsKey(pair.name)) values[pair.name] = pair.value
    }
    return Credential(
        cookie = cookie,
        uid = values["uid"].orEmpty(),
        uidKey = values["uid_key"].orEmpty(),
        utype = values["utype"].orEmpty(),
    )
}

fun xsrfOfCredential(credential: Credential?): String {
    val fromCookie = xsrfOfCookie(credential?.cookie)
    return fromCookie.ifEmpty { randomHex(4) }
}

fun retcodeOf(payload: J?): Int? {
    val obj = payload as? J.Obj ?: return null
    for (name in listOf("retcode", "retCode", "cgicode", "code")) {
        val raw = obj.fields[name] ?: continue
        val text = raw.asStringOrNull()?.trim().orEmpty()
        if (text.isEmpty()) continue
        return text.toLongOrNull()?.toInt() ?: text.toDoubleOrNull()?.toInt()
    }
    return null
}

fun businessErrorOf(payload: J?): BusinessError? {
    val retcode = retcodeOf(payload) ?: return null
    if (retcode == 0) return null
    val upstreamMessage = payload.field("msg").asStringOrNull()?.trim()
        ?: payload.field("message").asStringOrNull()?.trim().orEmpty()
    val fallback = RETCODE_TEXT[retcode] ?: "retcode $retcode"
    val status = RETCODE_STATUS[retcode] ?: 502
    val message = if (upstreamMessage.isNullOrEmpty()) fallback else upstreamMessage
    return BusinessError(
        retcode = retcode,
        status = status,
        message = if (status == 502 && message.isNotEmpty()) "retcode $retcode：$message" else message,
        signIn = if (retcode in SIGN_IN_EXPIRED_RETCODES) "expired" else "",
    )
}

fun openAiErrorBody(message: String, status: Int, retcode: Int? = null): String {
    val payload = jobj(
        "error" to jobj(
            "message" to jstr(message),
            "type" to jstr("provider_error"),
        ),
    )
    if (retcode != null) (payload.fields["error"] as J.Obj).fields["code"] = jnum(retcode)
    return payload.toJson()
}

fun stringHash(vararg parts: String): String {
    val digest = java.security.MessageDigest.getInstance("SHA-256")
    for (part in parts) {
        digest.update(part.toByteArray(Charsets.UTF_8))
        digest.update(0)
    }
    val bytes = digest.digest()
    val sb = StringBuilder(16)
    for (i in 0 until 8) {
        val v = bytes[i].toInt() and 0xFF
        if (v < 16) sb.append('0')
        sb.append(v.toString(16))
    }
    return sb.toString()
}
