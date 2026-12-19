package com.tdocs.gateway

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.tdocs.gateway.data.AccountStore
import com.tdocs.gateway.data.AppUpdater
import com.tdocs.gateway.data.Config
import com.tdocs.gateway.data.Export
import com.tdocs.gateway.data.GatewayRuntime
import com.tdocs.gateway.data.UpdateCheckResult
import com.tdocs.gateway.data.UpdateDownloadResult
import com.tdocs.gateway.data.UpdateInstallResult
import com.tdocs.gateway.data.UpdateManifest
import com.tdocs.gateway.service.GatewayService
import com.tdocs.gateway.ui.AccountsScreen
import com.tdocs.gateway.ui.GatewayScreen
import com.tdocs.gateway.ui.LogsScreen
import com.tdocs.gateway.ui.Palette
import com.tdocs.gateway.ui.Screen
import com.tdocs.gateway.ui.SettingsScreen
import com.tdocs.gateway.ui.Ui
import java.net.Inet4Address
import java.net.NetworkInterface
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : Activity() {
    lateinit var palette: Palette
        private set
    lateinit var config: Config
        private set
    lateinit var accounts: AccountStore
        private set

    private lateinit var content: FrameLayout
    private lateinit var statusWrap: LinearLayout
    private lateinit var statusDot: View
    private lateinit var statusLabel: TextView

    private lateinit var gatewayScreen: GatewayScreen
    private lateinit var accountsScreen: AccountsScreen
    private lateinit var logsScreen: LogsScreen
    private lateinit var settingsScreen: SettingsScreen
    private lateinit var screens: List<Screen>

    private class TabItem(val wrap: LinearLayout, val icon: ImageView, val label: TextView, val indicator: View)

    private val tabs = ArrayList<TabItem>()
    private var tabIndex = 0
    private var resumed = false
    private var lastRunning = false
    private val handler = Handler(Looper.getMainLooper())
    private var tickCount = 0L

    private var updateChecking = false
    private var updateDownloading = false
    private var pendingUpdate: UpdateManifest? = null
    private var updateProgress: AlertDialog? = null

    private val ticker = object : Runnable {
        override fun run() {
            if (!resumed) return
            tickCount++
            gatewayScreen.refresh()
            updateTopStatus()
            if (tabIndex == 1) accountsScreen.refreshIfNeeded()
            if (tabIndex == 2) logsScreen.refreshIfNeeded()
            handler.postDelayed(this, 1000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        palette = Palette(this)
        config = Config(this)
        accounts = AccountStore(this)
        window.statusBarColor = palette.bg
        window.navigationBarColor = palette.surface
        if (!palette.dark) {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility =
                View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        }

        gatewayScreen = GatewayScreen(this)
        accountsScreen = AccountsScreen(this)
        logsScreen = LogsScreen(this)
        settingsScreen = SettingsScreen(this)
        screens = listOf(gatewayScreen, accountsScreen, logsScreen, settingsScreen)

        setContentView(buildShell())
        for (screen in screens) screen.refresh()
        selectTab(0)
        updateTopStatus()

        handler.postDelayed({
            if (config.desiredRunning && !GatewayRuntime.state.running) startGatewayInternal()
        }, 200)
        if (config.desiredRunning) handler.postDelayed({ if (GatewayRuntime.state.running) ensureNotificationPermission() }, 700)

        AppUpdater.setInstallListener { success, message ->
            if (success) {
                Ui.toast(this, "更新已安装")
            } else if (message.isNotEmpty()) {
                Ui.toast(this, "安装未完成：$message")
            }
        }
        handler.postDelayed({ maybeAutoCheckUpdates() }, 1200)
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        handler.post(ticker)
        val pending = pendingUpdate
        if (pending != null && !updateDownloading && AppUpdater.canInstall()) {
            pendingUpdate = null
            startUpdateDownload(pending)
        }
    }

    override fun onDestroy() {
        AppUpdater.setInstallListener(null)
        updateProgress?.dismiss()
        updateProgress = null
        super.onDestroy()
    }

    override fun onPause() {
        resumed = false
        handler.removeCallbacks(ticker)
        super.onPause()
    }

    private fun buildShell(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(palette.bg)
        }

        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(18), dp(10), dp(14), dp(8))
        }
        val logo = ImageView(this).apply {
            setImageResource(R.mipmap.ic_launcher)
            layoutParams = LinearLayout.LayoutParams(dp(34), dp(34))
        }
        top.addView(logo)
        val titleWrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), 0, 0, 0)
        }
        titleWrap.addView(Ui.text(this, "文档网关", 18.5f, palette.text, bold = true))
        titleWrap.addView(Ui.text(this, "Docs AI · OpenAI 兼容", 10f, palette.textDim))
        top.addView(titleWrap)
        top.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(0, 1, 1f) })

        statusWrap = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(6), dp(10), dp(6))
            background = Ui.rounded(palette.surfaceAlt, 99, this@MainActivity)
            isClickable = true
            setOnClickListener { selectTab(0) }
        }
        statusDot = Ui.dot(this, palette.textDim, 7)
        statusWrap.addView(statusDot)
        statusLabel = Ui.text(this, "已停止", 11f, palette.textDim, bold = true).apply {
            setPadding(dp(6), 0, 0, 0)
        }
        statusWrap.addView(statusLabel)
        top.addView(statusWrap)
        root.addView(top, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        content = FrameLayout(this)
        root.addView(content, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        val tabBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(palette.surface)
        }
        val topLine = View(this).apply { setBackgroundColor(palette.line) }
        val tabColumn = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        tabColumn.addView(topLine, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)))
        val tabRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(4), 0, dp(2))
        }
        val labels = listOf("网关", "账号", "日志", "设置")
        val icons = listOf(R.drawable.ic_link, R.drawable.ic_person_add, R.drawable.ic_stat_gateway, R.drawable.ic_settings)
        for (i in labels.indices) {
            val wrap = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(0, dp(6), 0, dp(3))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                isClickable = true
                setOnClickListener { selectTab(i) }
            }
            val icon = ImageView(this).apply {
                setImageResource(icons[i])
                layoutParams = LinearLayout.LayoutParams(dp(19), dp(19))
                setColorFilter(palette.textDim)
            }
            wrap.addView(icon)
            val label = Ui.text(this, labels[i], 10.5f, palette.textDim, bold = true).apply {
                setPadding(0, dp(2), 0, 0)
            }
            wrap.addView(label)
            val indicator = View(this).apply {
                background = Ui.rounded(palette.accent, 99, this@MainActivity)
                alpha = 0f
            }
            wrap.addView(indicator, LinearLayout.LayoutParams(dp(18), dp(2)).apply { topMargin = dp(3) })
            tabRow.addView(wrap)
            tabs.add(TabItem(wrap, icon, label, indicator))
        }
        tabColumn.addView(tabRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        tabBar.addView(tabColumn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(tabBar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        return root
    }

    fun refreshGatewayScreen() {
        gatewayScreen.refresh()
    }

    fun selectTab(index: Int) {
        if (index !in screens.indices) return
        val changed = index != tabIndex || content.childCount == 0
        tabIndex = index
        if (changed) {
            content.removeAllViews()
            content.addView(
                screens[index].view,
                FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
            )
            screens[index].view.alpha = 0f
            screens[index].view.animate().alpha(1f).setDuration(150).start()
            screens[index].refresh()
        }
        for (i in tabs.indices) {
            val active = i == index
            tabs[i].icon.setColorFilter(if (active) palette.accent else palette.textDim)
            tabs[i].label.setTextColor(if (active) palette.accent else palette.textDim)
            tabs[i].indicator.animate().alpha(if (active) 1f else 0f).setDuration(150).start()
        }
    }

    private fun updateTopStatus() {
        val state = GatewayRuntime.state
        val running = state.running
        val error = !running && state.lastError.isNotEmpty()
        val color = when {
            running -> palette.success
            error -> palette.danger
            else -> palette.textDim
        }
        val label = when {
            running -> "运行中"
            error -> "异常"
            else -> "已停止"
        }
        if (label != statusLabel.text || running != lastRunning) {
            statusLabel.text = label
            statusLabel.setTextColor(color)
            (statusDot.background as? android.graphics.drawable.GradientDrawable)?.setColor(color)
            statusWrap.background = Ui.rounded(
                if (running) Ui.withAlpha(palette.success, 0.10f) else if (error) Ui.withAlpha(palette.danger, 0.10f) else palette.surfaceAlt,
                99,
                this,
            )
            lastRunning = running
        }
    }

    fun toggleGateway() {
        if (GatewayRuntime.state.running) {
            stopGateway()
        } else {
            if (accounts.active() == null) {
                AlertDialog.Builder(this)
                    .setTitle("还没有账号")
                    .setMessage("网关需要一个腾讯文档账号。现在去扫码登录？")
                    .setPositiveButton("去登录") { _, _ -> openLogin() }
                    .setNegativeButton("取消", null)
                    .show()
                return
            }
            ensureNotificationPermission()
            startGateway()
        }
    }

    fun startGateway() {
        config.desiredRunning = true
        startGatewayInternal()
    }

    private fun startGatewayInternal() {
        val intent = Intent(this, GatewayService::class.java)
        try {
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(intent) else startService(intent)
        } catch (exception: Exception) {
            config.desiredRunning = false
            Ui.toast(this, "启动失败：${exception.message ?: "系统限制后台服务"}")
        }
    }

    fun stopGateway() {
        config.desiredRunning = false
        stopService(Intent(this, GatewayService::class.java))
    }

    fun restartGateway() {
        stopService(Intent(this, GatewayService::class.java))
        config.desiredRunning = true
        handler.postDelayed({
            if (config.desiredRunning) startGatewayInternal()
        }, 800)
    }

    private fun ensureNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 1001)
        }
    }

    fun openLogin() {
        startActivityForResult(
            Intent(this, LoginActivity::class.java)
                .putExtra(LoginActivity.EXTRA_ADD_ACCOUNT, true),
            42,
        )
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 42 && resultCode == RESULT_OK) {
            accountsScreen.refresh()
            gatewayScreen.refresh()
            if (tabIndex == 1) accountsScreen.refreshIfNeeded(force = true)
        }
    }

    fun lanAddress(): String? {
        try {
            val wifi = applicationContext.getSystemService(android.content.Context.WIFI_SERVICE) as android.net.wifi.WifiManager
            @Suppress("DEPRECATION")
            val ip = wifi.connectionInfo.ipAddress
            if (ip != 0) {
                return String.format(
                    Locale.US,
                    "%d.%d.%d.%d",
                    ip and 0xff,
                    (ip shr 8) and 0xff,
                    (ip shr 16) and 0xff,
                    (ip shr 24) and 0xff,
                )
            }
        } catch (_: Exception) {
        }
        try {
            for (network in NetworkInterface.getNetworkInterfaces()) {
                if (!network.isUp || network.isLoopback) continue
                for (address in network.inetAddresses) {
                    if (address is Inet4Address && !address.isLoopbackAddress) {
                        val host = address.hostAddress ?: continue
                        if (host.startsWith("192.168.") || host.startsWith("10.") || host.startsWith("172.")) return host
                    }
                }
            }
        } catch (_: Exception) {
        }
        return null
    }

    fun showImportDialog() {
        val input = EditText(this).apply {
            hint = "粘贴 magpie 账号 JSON，例如 {\"tdocs\":{…}}"
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(palette.text)
            setHintTextColor(palette.textDim)
            gravity = Gravity.TOP or Gravity.START
            minLines = 6
            maxLines = 10
            background = Ui.shape(palette.surfaceAlt, 12, palette.line, this@MainActivity)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            typeface = android.graphics.Typeface.MONOSPACE
        }
        val wrap = FrameLayout(this).apply {
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(input, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(180)))
        }
        AlertDialog.Builder(this)
            .setTitle("导入账号")
            .setView(wrap)
            .setPositiveButton("导入") { _, _ ->
                val text = input.text.toString().trim()
                if (text.isEmpty()) return@setPositiveButton
                try {
                    val count = accounts.importJson(text)
                    if (count <= 0) {
                        Ui.toast(this, "没有识别到账号，请检查 JSON 格式")
                    } else {
                        accountsScreen.refresh()
                        gatewayScreen.refresh()
                        Ui.toast(this, "已导入 $count 个账号")
                    }
                } catch (exception: Exception) {
                    Ui.toast(this, "导入失败：${exception.message ?: "格式错误"}")
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    fun showExportDialog() {
        val all = accounts.all()
        if (all.isEmpty()) {
            Ui.toast(this, "还没有账号可导出")
            return
        }
        val json = accounts.exportJson()
        val textView = Ui.text(this, json, 11f, palette.text, mono = true, lineSpacing = 1.2f).apply {
            setTextIsSelectable(true)
            setPadding(dp(4), dp(4), dp(4), dp(4))
        }
        val scroll = ScrollView(this).apply {
            setPadding(dp(16), dp(8), dp(16), 0)
            addView(textView, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        AlertDialog.Builder(this)
            .setTitle("导出账号 JSON")
            .setView(scroll)
            .setPositiveButton("复制") { _, _ -> Ui.copy(this, "账号 JSON", json) }
            .setNeutralButton("保存到下载") { _, _ ->
                try {
                    val name = "docs-gateway-accounts-" + SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date()) + ".json"
                    val path = Export.saveJson(this, name, json)
                    AlertDialog.Builder(this)
                        .setTitle("已保存")
                        .setMessage(path)
                        .setPositiveButton("复制路径") { _, _ -> Ui.copy(this, "路径", path) }
                        .setNegativeButton("关闭", null)
                        .show()
                } catch (exception: Exception) {
                    Ui.toast(this, "保存失败：${exception.message ?: "写入异常"}")
                }
            }
            .setNegativeButton("关闭", null)
            .show()
    }

    fun showQuotaDialog(accountId: String) {
        Ui.toast(this, "正在刷新额度…")
        Thread {
            val account = accounts.find(accountId)
            if (account == null) {
                handler.post { Ui.toast(this, "账号已不存在") }
                return@Thread
            }
            try {
                val summary = com.tdocs.gateway.data.Api.quota(account.credential())
                accounts.updateQuota(account.id, summary)
                handler.post {
                    accountsScreen.refreshIfNeeded(force = true)
                    Ui.toast(this, summary.balanceText.ifBlank { "额度已刷新" })
                }
            } catch (exception: Exception) {
                if (exception is com.tdocs.gateway.core.UpstreamException && (exception.status == 401 || exception.signIn == "expired")) {
                    accounts.markExpired(account.id)
                }
                handler.post {
                    accountsScreen.refreshIfNeeded(force = true)
                    Ui.toast(this, "刷新失败：${exception.message ?: "网络异常"}")
                }
            }
        }.start()
    }

    // ---------------- 应用内更新 ----------------

    /** 手动检查更新（设置页入口）；自动检查不走这里，也不会弹“已是最新”的提示。 */
    fun checkUpdates(manual: Boolean) {
        if (updateChecking) {
            if (manual) Ui.toast(this, "正在检查更新…")
            return
        }
        updateChecking = true
        if (manual) Ui.toast(this, "正在检查更新…")
        AppUpdater.check { result ->
            updateChecking = false
            when (result) {
                is UpdateCheckResult.Available -> showUpdateDialog(result.manifest)
                is UpdateCheckResult.UpToDate -> {
                    AppUpdater.markAutoChecked()
                    if (manual) Ui.toast(this, "已是最新版本 v${AppUpdater.currentVersionName}")
                }
                is UpdateCheckResult.Failed -> if (manual) Ui.toast(this, "检查更新失败：${result.message}")
            }
        }
    }

    private fun maybeAutoCheckUpdates() {
        if (!AppUpdater.shouldAutoCheck()) return
        AppUpdater.check { result ->
            when (result) {
                is UpdateCheckResult.Available -> {
                    AppUpdater.markAutoChecked()
                    if (AppUpdater.lastNotifiedVersion() < result.manifest.versionCode) {
                        AppUpdater.markNotified(result.manifest.versionCode)
                        showUpdateDialog(result.manifest)
                    }
                }
                is UpdateCheckResult.UpToDate -> AppUpdater.markAutoChecked()
                is UpdateCheckResult.Failed -> {}
            }
        }
    }

    private fun showUpdateDialog(manifest: UpdateManifest) {
        val notes = manifest.notes.trim()
        val message = buildString {
            append("当前版本 v").append(AppUpdater.currentVersionName)
            append(" → 新版本 v").append(manifest.versionName)
            if (manifest.sizeBytes > 0) append("（").append(formatSize(manifest.sizeBytes)).append("）")
            append("\n\n")
            if (notes.isNotEmpty()) append(notes) else append("建议更新到最新版本。")
            append("\n\n覆盖安装，账号和设置都会保留。")
        }
        val builder = AlertDialog.Builder(this)
            .setTitle("发现新版本 v${manifest.versionName}")
            .setMessage(message)
            .setPositiveButton("立即更新") { _, _ -> beginUpdate(manifest) }
        if (!manifest.forceUpdate) builder.setNegativeButton("稍后再说", null)
        val dialog = builder.create()
        dialog.setCanceledOnTouchOutside(!manifest.forceUpdate)
        dialog.show()
    }

    private fun beginUpdate(manifest: UpdateManifest) {
        if (updateDownloading) {
            Ui.toast(this, "正在下载更新，请稍候")
            return
        }
        if (!AppUpdater.canInstall()) {
            pendingUpdate = manifest
            Ui.toast(this, "请打开“允许安装应用”开关，返回后会自动继续")
            if (!AppUpdater.openInstallPermissionSettings(this)) {
                pendingUpdate = null
                Ui.toast(this, "无法打开系统设置，请到系统设置中允许本应用安装应用")
            }
            return
        }
        startUpdateDownload(manifest)
    }

    private fun startUpdateDownload(manifest: UpdateManifest) {
        if (updateDownloading) return
        updateDownloading = true
        val dialog = AlertDialog.Builder(this)
            .setTitle("正在下载更新 v${manifest.versionName}")
            .setMessage("0%")
            .setCancelable(false)
            .create()
        updateProgress = dialog
        dialog.show()
        AppUpdater.download(manifest, onProgress = { percent ->
            if (updateProgress === dialog) {
                dialog.setMessage(
                    if (percent >= 100) "下载完成，正在校验安装包…"
                    else "已下载 $percent%" + if (manifest.sizeBytes > 0) " / ${formatSize(manifest.sizeBytes)}" else "",
                )
            }
        }, callback = { result ->
            updateDownloading = false
            if (updateProgress === dialog) {
                dialog.dismiss()
                updateProgress = null
            }
            when (result) {
                is UpdateDownloadResult.Done -> installUpdate(result.file)
                is UpdateDownloadResult.Failed -> Ui.toast(this, "下载失败：${result.message}")
            }
        })
    }

    private fun installUpdate(file: java.io.File) {
        AppUpdater.install(file) { result ->
            when (result) {
                is UpdateInstallResult.Submitted -> Ui.toast(this, "请在系统弹窗中确认安装")
                is UpdateInstallResult.NeedsPermission -> Ui.toast(this, "需要允许“安装未知应用”后重试")
                is UpdateInstallResult.Failed -> Ui.toast(this, "无法安装更新：${result.message}")
            }
        }
    }

    private fun formatSize(bytes: Long): String =
        if (bytes >= 1024L * 1024L) String.format(Locale.US, "%.1f MB", bytes / 1048576.0)
        else String.format(Locale.US, "%.0f KB", bytes / 1024.0)

    fun curlSnippet(): String {
        val base = "http://127.0.0.1:${config.port}/v1"
        return "curl $base/chat/completions \\\n  -H \"Content-Type: application/json\" \\\n  -H \"Authorization: Bearer ${config.apiKey}\" \\\n  -d '{\"model\":\"hy4-flash-free\",\"stream\":false,\"messages\":[{\"role\":\"user\",\"content\":\"你好\"}]}'"
    }

    fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
