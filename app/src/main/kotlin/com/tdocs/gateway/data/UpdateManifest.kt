package com.tdocs.gateway.data

import com.tdocs.gateway.core.J
import com.tdocs.gateway.core.JsonParser
import com.tdocs.gateway.core.arrayItems
import com.tdocs.gateway.core.asBoolOrNull
import com.tdocs.gateway.core.asIntOrNull
import com.tdocs.gateway.core.asLongOrNull
import com.tdocs.gateway.core.asStringOrNull
import com.tdocs.gateway.core.field
import java.util.Base64

/**
 * 应用内更新使用的版本清单。清单是放在公开仓库里的静态 JSON，不依赖任何后端服务。
 *
 * 约定字段：
 * - versionCode：必须严格大于当前安装包的 versionCode 才提示更新；
 * - versionName：展示给用户的版本号；
 * - apkUrl / apkUrls：HTTPS 下载地址，支持多个镜像按顺序回退（apkUrl 单个 + apkUrls 数组）；
 * - sha256：安装包 SHA-256，小写十六进制，下载后必须校验；
 * - sizeBytes：可选，安装包字节数，用于进度和完整性预检；
 * - forceUpdate：可选，true 时不显示“稍后再说”；
 * - notes：可选，更新说明。
 */
data class UpdateManifest(
    val versionCode: Int,
    val versionName: String,
    val apkUrls: List<String>,
    val sha256: String,
    val sizeBytes: Long,
    val forceUpdate: Boolean,
    val notes: String,
)

object UpdateManifestParser {
    private val SHA256 = Regex("^[0-9a-f]{64}$")

    fun parse(raw: String): UpdateManifest? {
        val root = JsonParser.parseOrNull(raw) ?: return null
        val versionCode = root.field("versionCode").asIntOrNull() ?: return null
        val versionName = root.field("versionName").asStringOrNull()?.trim().orEmpty()
        val single = root.field("apkUrl").asStringOrNull()?.trim().orEmpty()
        val list = root.field("apkUrls").arrayItems().mapNotNull { it.asStringOrNull()?.trim() }
        val urls = (listOf(single) + list).filter { it.isNotEmpty() }.distinct()
        val sha256 = root.field("sha256").asStringOrNull()?.trim()?.lowercase().orEmpty()
        val sizeBytes = (root.field("sizeBytes").asLongOrNull() ?: 0L).coerceAtLeast(0L)
        val forceUpdate = root.field("forceUpdate").asBoolOrNull() ?: false
        val notes = root.field("notes").asStringOrNull().orEmpty()

        if (versionCode <= 0 || versionName.isEmpty() || urls.isEmpty()) return null
        if (urls.any { !it.startsWith("https://") }) return null
        if (!SHA256.matches(sha256)) return null

        return UpdateManifest(
            versionCode = versionCode,
            versionName = versionName,
            apkUrls = urls,
            sha256 = sha256,
            sizeBytes = sizeBytes,
            forceUpdate = forceUpdate,
            notes = notes,
        )
    }
}

/** 更新清单与安装包所在的公开地址，按顺序回退。 */
object UpdateConfig {
    val manifestUrls: List<String> = listOf(
        "https://raw.githubusercontent.com/mod1900/docs-gateway-updates/main/update.json",
        "https://cdn.jsdelivr.net/gh/mod1900/docs-gateway-updates@main/update.json",
        "https://fastly.jsdelivr.net/gh/mod1900/docs-gateway-updates@main/update.json",
    )
}

/** 安装包镜像兼容处理：以 .b64 结尾的地址返回的是 Base64 文本，需要在本地解码回 APK 字节。 */
object UpdatePayload {
    fun isBase64Url(url: String): Boolean =
        url.substringBefore('?').substringBefore('#').lowercase().endsWith(".b64")

    fun decodeIfNeeded(raw: ByteArray): ByteArray {
        if (!looksLikeBase64Zip(raw)) return raw
        return try {
            Base64.getMimeDecoder().decode(String(raw, Charsets.US_ASCII))
        } catch (_: IllegalArgumentException) {
            raw
        }
    }

    /** APK 是 ZIP，开头字节为 "PK\u0003\u0004"，其 Base64 文本以 "UEsDB" 开头。 */
    private fun looksLikeBase64Zip(raw: ByteArray): Boolean {
        if (raw.size < 5) return false
        val prefix = byteArrayOf('U'.code.toByte(), 'E'.code.toByte(), 's'.code.toByte(), 'D'.code.toByte(), 'B'.code.toByte())
        for (i in prefix.indices) {
            if (raw[i] != prefix[i]) return false
        }
        return true
    }

    /** 估算 Base64 镜像下载时的原始字节总数，用于进度显示；未知时返回 0。 */
    fun expectedRawSize(url: String, sizeBytes: Long): Long {
        if (sizeBytes <= 0L) return 0L
        return if (isBase64Url(url)) sizeBytes / 3L * 4L + 16L else sizeBytes
    }
}