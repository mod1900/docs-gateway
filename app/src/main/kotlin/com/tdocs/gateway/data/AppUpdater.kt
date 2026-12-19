package com.tdocs.gateway.data

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import com.tdocs.gateway.BuildConfig
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

sealed class UpdateCheckResult {
    data class Available(val manifest: UpdateManifest) : UpdateCheckResult()
    object UpToDate : UpdateCheckResult()
    data class Failed(val message: String) : UpdateCheckResult()
}

sealed class UpdateDownloadResult {
    data class Done(val file: File) : UpdateDownloadResult()
    data class Failed(val message: String) : UpdateDownloadResult()
}

sealed class UpdateInstallResult {
    object Submitted : UpdateInstallResult()
    object NeedsPermission : UpdateInstallResult()
    data class Failed(val message: String) : UpdateInstallResult()
}

/**
 * 应用内更新：
 * 1. 拉取 GitHub 上的静态版本清单，比较 versionCode；
 * 2. 后台线程下载 APK（支持多个镜像与 .b64 文本镜像），校验大小与 SHA-256；
 * 3. 校验包名、版本、签名后交给系统 PackageInstaller 安装（系统弹窗确认，不静默安装）。
 *
 * 所有回调都在主线程执行。安装会保留账号与设置（同签名覆盖安装）。
 */
object AppUpdater {
    private const val PREFS = "docs_gateway_update"
    private const val KEY_LAST_CHECK = "last_check"
    private const val KEY_NOTIFIED = "notified_version"
    private const val AUTO_CHECK_INTERVAL_MS = 24L * 60 * 60 * 1000
    private const val REQUEST_INSTALL = 0x5511
    private const val CONNECT_TIMEOUT_MS = 15_000
    private const val READ_TIMEOUT_MS = 30_000
    private const val MAX_MANIFEST_BYTES = 256L * 1024
    private const val MAX_APK_BYTES = 64L * 1024 * 1024
    private const val MAX_REDIRECTS = 5

    private lateinit var appContext: Context
    private lateinit var actionInstallStatus: String
    private var initialized = false
    private val main = Handler(Looper.getMainLooper())

    @Volatile
    private var installListener: ((Boolean, String) -> Unit)? = null

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != actionInstallStatus) return
            val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
            if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                val confirmation: Intent? = if (Build.VERSION.SDK_INT >= 33) {
                    intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(Intent.EXTRA_INTENT)
                }
                if (confirmation == null) {
                    notifyInstall(false, "系统安装器没有返回确认界面")
                    return
                }
                confirmation.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                val launched = runCatching { appContext.startActivity(confirmation) }.isSuccess
                if (!launched) notifyInstall(false, "无法打开系统安装器，请重试")
                return
            }
            if (status == PackageInstaller.STATUS_SUCCESS) {
                notifyInstall(true, "")
            } else {
                val raw = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
                notifyInstall(false, describeInstallError(status, raw))
            }
        }
    }

    fun init(context: Context) {
        if (initialized) return
        appContext = context.applicationContext
        actionInstallStatus = "${appContext.packageName}.UPDATE_INSTALL_STATUS"
        val filter = IntentFilter(actionInstallStatus)
        runCatching {
            if (Build.VERSION.SDK_INT >= 33) {
                appContext.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                appContext.registerReceiver(receiver, filter)
            }
        }
        initialized = true
    }

    /** 界面层注册安装结果回调（系统安装器确认/取消/失败）。传 null 取消注册。 */
    fun setInstallListener(listener: ((Boolean, String) -> Unit)?) {
        installListener = listener
    }

    private fun notifyInstall(success: Boolean, message: String) {
        val listener = installListener ?: return
        main.post { listener(success, message) }
    }

    // ---------------- 版本信息与自动检查节流 ----------------

    val currentVersionName: String
        get() = BuildConfig.VERSION_NAME

    val currentVersionCode: Long
        get() = BuildConfig.VERSION_CODE.toLong()

    fun shouldAutoCheck(): Boolean {
        val last = prefs().getLong(KEY_LAST_CHECK, 0L)
        return System.currentTimeMillis() - last > AUTO_CHECK_INTERVAL_MS
    }

    fun markAutoChecked() {
        prefs().edit().putLong(KEY_LAST_CHECK, System.currentTimeMillis()).apply()
    }

    fun lastNotifiedVersion(): Int = prefs().getInt(KEY_NOTIFIED, 0)

    fun markNotified(versionCode: Int) {
        prefs().edit().putInt(KEY_NOTIFIED, versionCode).apply()
    }

    // ---------------- 检查更新 ----------------

    fun check(callback: (UpdateCheckResult) -> Unit) {
        Thread({
            var lastError = "无法连接更新服务器"
            var result: UpdateCheckResult? = null
            for (manifestUrl in UpdateConfig.manifestUrls) {
                try {
                    val raw = String(readUrl(manifestUrl, MAX_MANIFEST_BYTES), Charsets.UTF_8)
                    val manifest = UpdateManifestParser.parse(raw)
                    if (manifest == null) {
                        lastError = "更新清单格式不正确"
                        continue
                    }
                    result = if (manifest.versionCode.toLong() > currentVersionCode) {
                        UpdateCheckResult.Available(manifest)
                    } else {
                        UpdateCheckResult.UpToDate
                    }
                    break
                } catch (error: Exception) {
                    lastError = error.message?.takeIf { it.isNotBlank() } ?: "无法连接更新服务器"
                }
            }
            val finalResult = result ?: UpdateCheckResult.Failed(lastError)
            main.post { callback(finalResult) }
        }, "docs-update-check").start()
    }

    // ---------------- 下载与校验 ----------------

    fun download(
        manifest: UpdateManifest,
        onProgress: (Int) -> Unit,
        callback: (UpdateDownloadResult) -> Unit,
    ) {
        Thread({
            val dir = File(appContext.cacheDir, "updates").apply { mkdirs() }
            val target = File(dir, "docs-gateway-${manifest.versionCode}.apk")
            if (isVerifiedFile(target, manifest)) {
                main.post {
                    onProgress(100)
                    callback(UpdateDownloadResult.Done(target))
                }
                return@Thread
            }

            var lastError = "下载失败"
            for (url in manifest.apkUrls) {
                val temp = File(dir, "download-${System.currentTimeMillis()}.part")
                try {
                    val expectedRaw = UpdatePayload.expectedRawSize(url, manifest.sizeBytes)
                    val raw = readUrl(url, MAX_APK_BYTES, expectedRaw) { percent ->
                        main.post { onProgress(percent) }
                    }
                    val apkBytes = UpdatePayload.decodeIfNeeded(raw)
                    if (apkBytes.size.toLong() > MAX_APK_BYTES) throw IOException("安装包超过大小上限")
                    if (manifest.sizeBytes > 0 && apkBytes.size.toLong() != manifest.sizeBytes) {
                        throw IOException("安装包大小与清单不一致")
                    }
                    if (sha256Hex(apkBytes) != manifest.sha256) throw IOException("SHA-256 校验不通过")
                    FileOutputStream(temp).use { it.write(apkBytes) }
                    if (target.exists()) target.delete()
                    if (!temp.renameTo(target)) {
                        temp.copyTo(target, overwrite = true)
                        temp.delete()
                    }
                    main.post {
                        onProgress(100)
                        callback(UpdateDownloadResult.Done(target))
                    }
                    return@Thread
                } catch (error: Exception) {
                    temp.delete()
                    lastError = error.message?.takeIf { it.isNotBlank() } ?: "下载失败"
                    main.post { onProgress(0) }
                }
            }
            main.post { callback(UpdateDownloadResult.Failed(lastError)) }
        }, "docs-update-download").start()
    }

    private fun isVerifiedFile(file: File, manifest: UpdateManifest): Boolean {
        if (!file.isFile) return false
        if (manifest.sizeBytes > 0 && file.length() != manifest.sizeBytes) return false
        return runCatching { sha256Hex(file.readBytes()) == manifest.sha256 }.getOrDefault(false)
    }

    // ---------------- 安装 ----------------

    fun canInstall(): Boolean =
        runCatching { appContext.packageManager.canRequestPackageInstalls() }.getOrDefault(false)

    /** 跳转到系统“安装未知应用”授权页；成功唤起返回 true。 */
    fun openInstallPermissionSettings(context: Context): Boolean {
        val packageUri = Uri.parse("package:${context.packageName}")
        val direct = runCatching {
            context.startActivity(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, packageUri)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }.isSuccess
        if (direct) return true
        return runCatching {
            context.startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }.isSuccess
    }

    fun install(file: File, callback: (UpdateInstallResult) -> Unit) {
        Thread({
            val result = try {
                doInstall(file)
            } catch (error: Exception) {
                UpdateInstallResult.Failed(error.message?.takeIf { it.isNotBlank() } ?: "无法启动系统安装器")
            }
            main.post { callback(result) }
        }, "docs-update-install").start()
    }

    private fun doInstall(file: File): UpdateInstallResult {
        if (!file.isFile) return UpdateInstallResult.Failed("安装包不存在，请重新下载")
        val pm = appContext.packageManager
        if (!pm.canRequestPackageInstalls()) return UpdateInstallResult.NeedsPermission

        val archive = archiveInfo(file) ?: return UpdateInstallResult.Failed("安装包无法解析")
        if (archive.packageName != appContext.packageName) {
            return UpdateInstallResult.Failed("安装包包名与当前应用不一致")
        }
        if (versionCodeOf(archive) <= currentVersionCode) {
            return UpdateInstallResult.Failed("安装包版本不高于当前版本")
        }
        val currentSigners = signerHashes(currentPackageInfo())
        val archiveSigners = signerHashes(archive)
        // Android 8.0/8.1 对 v2-only APK 可能拿不到签名集合；此时 SHA-256 已锁定整包，
        // 证书一致性仍由系统安装器强制校验，不在这里误判为签名不一致。
        if (currentSigners.isNotEmpty() && archiveSigners.isNotEmpty() && currentSigners != archiveSigners) {
            return UpdateInstallResult.Failed("安装包签名与当前应用不一致，无法覆盖安装")
        }

        val installer = pm.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(appContext.packageName)
            setSize(file.length())
        }
        val sessionId = installer.createSession(params)
        try {
            installer.openSession(sessionId).use { session ->
                session.openWrite("base.apk", 0, file.length()).use { output ->
                    file.inputStream().use { input -> input.copyTo(output) }
                    session.fsync(output)
                }
                val intent = Intent(actionInstallStatus).setPackage(appContext.packageName)
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                    (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
                val pending = PendingIntent.getBroadcast(appContext, REQUEST_INSTALL, intent, flags)
                session.commit(pending.intentSender)
            }
        } catch (error: Exception) {
            runCatching { installer.abandonSession(sessionId) }
            throw error
        }
        return UpdateInstallResult.Submitted
    }

    // ---------------- 包信息与签名工具 ----------------

    private fun archiveInfo(file: File): PackageInfo? {
        val pm = appContext.packageManager
        val flags = signatureFlags()
        return if (Build.VERSION.SDK_INT >= 33) {
            pm.getPackageArchiveInfo(file.absolutePath, PackageManager.PackageInfoFlags.of(flags.toLong()))
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageArchiveInfo(file.absolutePath, flags)
        }
    }

    private fun currentPackageInfo(): PackageInfo {
        val pm = appContext.packageManager
        val flags = signatureFlags()
        return if (Build.VERSION.SDK_INT >= 33) {
            pm.getPackageInfo(appContext.packageName, PackageManager.PackageInfoFlags.of(flags.toLong()))
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(appContext.packageName, flags)
        }
    }

    private fun signatureFlags(): Int =
        if (Build.VERSION.SDK_INT >= 28) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            @Suppress("DEPRECATION")
            PackageManager.GET_SIGNATURES
        }

    private fun signerHashes(info: PackageInfo): Set<String> {
        val signatures: Array<Signature>? = if (Build.VERSION.SDK_INT >= 28) {
            info.signingInfo?.apkContentsSigners
        } else {
            @Suppress("DEPRECATION")
            info.signatures
        }
        return signatures?.map { sha256Hex(it.toByteArray()) }?.toSet().orEmpty()
    }

    private fun versionCodeOf(info: PackageInfo): Long =
        if (Build.VERSION.SDK_INT >= 28) {
            info.longVersionCode
        } else {
            @Suppress("DEPRECATION")
            info.versionCode.toLong()
        }

    private fun describeInstallError(status: Int, rawMessage: String?): String = when (status) {
        PackageInstaller.STATUS_FAILURE_BLOCKED -> "系统阻止了本次安装，请检查安全设置后重试"
        PackageInstaller.STATUS_FAILURE_ABORTED -> "安装已取消"
        PackageInstaller.STATUS_FAILURE_CONFLICT -> "安装包与已安装应用的签名冲突，无法覆盖安装"
        PackageInstaller.STATUS_FAILURE_INVALID -> "安装包无效或已损坏"
        PackageInstaller.STATUS_FAILURE_STORAGE -> "存储空间不足"
        PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> "安装包与当前系统不兼容"
        else -> rawMessage?.takeIf { it.isNotBlank() } ?: "安装失败（错误码 $status）"
    }

    // ---------------- 网络与文件工具 ----------------

    private fun readUrl(
        url: String,
        maxBytes: Long,
        expectedBytes: Long = 0L,
        onProgress: ((Int) -> Unit)? = null,
    ): ByteArray {
        var current = URL(url)
        var hops = 0
        while (true) {
            val connection = current.openConnection() as? HttpURLConnection
                ?: throw IOException("下载地址不是 HTTP 连接")
            connection.instanceFollowRedirects = false
            connection.connectTimeout = CONNECT_TIMEOUT_MS
            connection.readTimeout = READ_TIMEOUT_MS
            connection.setRequestProperty("User-Agent", "DocsGateway/${BuildConfig.VERSION_NAME}")
            connection.setRequestProperty("Accept", "*/*")
            try {
                val code = connection.responseCode
                if (code in 300..399) {
                    val location = connection.getHeaderField("Location")
                    if (location.isNullOrBlank() || hops >= MAX_REDIRECTS) throw IOException("下载地址重定向异常")
                    current = URL(current, location)
                    hops++
                    connection.disconnect()
                    continue
                }
                if (code !in 200..299) throw IOException("服务器返回 HTTP $code")
                val length = connection.contentLengthLong
                if (length > maxBytes) throw IOException("文件超过大小上限")
                val total = when {
                    expectedBytes > 0L -> expectedBytes
                    length > 0L -> length
                    else -> 0L
                }
                var bytes = 0L
                var lastPercent = -1
                val out = ByteArrayOutputStream(if (length in 1..(4L * 1024 * 1024)) length.toInt() else 8192)
                connection.inputStream.use { input ->
                    val buffer = ByteArray(32 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        if (read == 0) continue
                        bytes += read
                        if (bytes > maxBytes) throw IOException("文件超过大小上限")
                        out.write(buffer, 0, read)
                        if (onProgress != null && total > 0L) {
                            val percent = ((bytes * 99) / total).toInt().coerceIn(0, 99)
                            if (percent != lastPercent) {
                                lastPercent = percent
                                onProgress(percent)
                            }
                        }
                    }
                }
                if (onProgress != null) onProgress(99)
                return out.toByteArray()
            } finally {
                connection.disconnect()
            }
        }
    }

    private fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        val hex = "0123456789abcdef"
        val sb = StringBuilder(digest.size * 2)
        for (byte in digest) {
            val value = byte.toInt() and 0xff
            sb.append(hex[value ushr 4]).append(hex[value and 0x0f])
        }
        return sb.toString()
    }

    private fun prefs() = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}