package com.tdocs.gateway

import com.tdocs.gateway.data.UpdateManifestParser
import com.tdocs.gateway.data.UpdatePayload
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class UpdateTest {
    private val sha = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"

    private fun manifestJson(
        versionCode: String = "7",
        apkUrl: String = "https://aka.doubaocdn.com/s/example",
        apkUrls: String = """["https://cdn.jsdelivr.net/gh/mod1900/docs-gateway-updates@main/apk/a.apk.b64","https://aka.doubaocdn.com/s/example"]""",
        sha256: String = sha,
    ): String = """
        {
          "versionCode": $versionCode,
          "versionName": "1.0.6",
          "apkUrl": "$apkUrl",
          "apkUrls": $apkUrls,
          "sha256": "$sha256",
          "sizeBytes": 191605,
          "forceUpdate": false,
          "notes": "修复若干问题\n优化性能"
        }
    """.trimIndent()

    @Test
    fun parsesCompleteManifest() {
        val manifest = UpdateManifestParser.parse(manifestJson())!!
        assertEquals(7, manifest.versionCode)
        assertEquals("1.0.6", manifest.versionName)
        assertEquals(sha, manifest.sha256)
        assertEquals(191605L, manifest.sizeBytes)
        assertFalse(manifest.forceUpdate)
        assertEquals("修复若干问题\n优化性能", manifest.notes)
        // apkUrl 在前，重复地址去重
        assertEquals(
            listOf(
                "https://aka.doubaocdn.com/s/example",
                "https://cdn.jsdelivr.net/gh/mod1900/docs-gateway-updates@main/apk/a.apk.b64",
            ),
            manifest.apkUrls,
        )
    }

    @Test
    fun optionalFieldsDefaultSafely() {
        val raw = """{"versionCode":7,"versionName":"1.0.6","apkUrls":["https://example.com/a.apk"],"sha256":"$sha"}"""
        val manifest = UpdateManifestParser.parse(raw)!!
        assertEquals(0L, manifest.sizeBytes)
        assertFalse(manifest.forceUpdate)
        assertEquals("", manifest.notes)
    }

    @Test
    fun rejectsInvalidManifests() {
        assertNull(UpdateManifestParser.parse("not json"))
        assertNull(UpdateManifestParser.parse("{}"))
        assertNull(UpdateManifestParser.parse(manifestJson(versionCode = "0")))
        assertNull(UpdateManifestParser.parse(manifestJson(versionCode = "\"abc\"")))
        assertNull(UpdateManifestParser.parse(manifestJson(apkUrl = "http://insecure.example/a.apk", apkUrls = "[]")))
        assertNull(UpdateManifestParser.parse(manifestJson(sha256 = "zzzz")))
        assertNull(UpdateManifestParser.parse(manifestJson(apkUrl = "", apkUrls = "[]")))
    }

    @Test
    fun acceptsUppercaseShaAndNormalizes() {
        val manifest = UpdateManifestParser.parse(manifestJson(sha256 = sha.uppercase()))!!
        assertEquals(sha, manifest.sha256)
    }

    @Test
    fun decodesBase64ZipPayload() {
        val apk = byteArrayOf('P'.code.toByte(), 'K'.code.toByte(), 3, 4) + ByteArray(2000) { (it % 251).toByte() }
        val encoded = Base64.getMimeEncoder(76, "\n".toByteArray()).encode(apk)
        assertArrayEquals(apk, UpdatePayload.decodeIfNeeded(encoded))
    }

    @Test
    fun leavesPlainApkUntouched() {
        val apk = byteArrayOf('P'.code.toByte(), 'K'.code.toByte(), 3, 4, 5, 6, 7)
        assertArrayEquals(apk, UpdatePayload.decodeIfNeeded(apk))
        assertTrue(UpdatePayload.decodeIfNeeded(ByteArray(0)).isEmpty())
    }

    @Test
    fun recognisesBase64UrlsAndEstimatesRawSize() {
        assertTrue(UpdatePayload.isBase64Url("https://cdn.jsdelivr.net/gh/x@main/apk/A_1.0.6.apk.b64"))
        assertTrue(UpdatePayload.isBase64Url("https://example.com/a.apk.B64?token=1"))
        assertFalse(UpdatePayload.isBase64Url("https://example.com/a.apk"))
        assertEquals(40000L, UpdatePayload.expectedRawSize("https://example.com/a.apk", 40000L))
        assertTrue(UpdatePayload.expectedRawSize("https://example.com/a.apk.b64", 30000L) >= 40000L)
        assertEquals(0L, UpdatePayload.expectedRawSize("https://example.com/a.apk.b64", 0L))
    }
}