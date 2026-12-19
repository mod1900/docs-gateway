package com.tdocs.gateway

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import com.tdocs.gateway.core.Tdocs
import com.tdocs.gateway.core.UpstreamException
import com.tdocs.gateway.core.credentialOfCookieString
import com.tdocs.gateway.core.mergeCookieStrings
import com.tdocs.gateway.data.AccountStore
import com.tdocs.gateway.data.Api
import com.tdocs.gateway.ui.Palette
import com.tdocs.gateway.ui.Ui

class LoginActivity : Activity() {
    private lateinit var palette: Palette
    private lateinit var web: WebView
    private lateinit var statusText: TextView
    private lateinit var progress: ProgressBar
    private lateinit var store: AccountStore
    private val handler = Handler(Looper.getMainLooper())

    private var polling = false
    private var validating = false
    private var destroyed = false
    private var lastTriedCookie = ""
    private var lastFailureAt = 0L
    @Volatile
    private var interceptedCookie = ""
    private var startedAt = 0L
    private var addingAccount = true

    private val pollTask = object : Runnable {
        override fun run() {
            if (destroyed || isFinishing) return
            if (System.currentTimeMillis() - startedAt > 12 * 60 * 1000L) {
                polling = false
                setStatus("等待超时，请点击刷新后重新扫码", busy = false)
                return
            }
            pollCookie()
            if (polling) handler.postDelayed(this, 1200)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        palette = Palette(this)
        store = AccountStore(this)
        addingAccount = intent.getBooleanExtra(EXTRA_ADD_ACCOUNT, true)
        window.statusBarColor = palette.bg
        window.navigationBarColor = palette.bg
        if (!palette.dark) {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility =
                View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        }
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(buildView())
        setupWebView()
        if (addingAccount) prepareNewAccountLogin() else startLoginPage()
    }

    /**
     * 只清除 WebView 的网页登录态，让二维码可以切换到另一个腾讯文档账号。
     * AccountStore 中已加密的账号完全不动，网关也不会因此退出当前账号。
     */
    private fun prepareNewAccountLogin() {
        setStatus("正在准备新账号登录…", busy = true)
        val cookies = CookieManager.getInstance()
        cookies.removeAllCookies {
            if (destroyed || isFinishing) return@removeAllCookies
            cookies.flush()
            interceptedCookie = ""
            lastTriedCookie = ""
            startLoginPage()
        }
    }

    private fun startLoginPage() {
        if (destroyed || isFinishing) return
        startedAt = System.currentTimeMillis()
        polling = true
        handler.postDelayed(pollTask, 1200)
        web.loadUrl(Tdocs.LOGIN_URL)
    }

    private fun buildView(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(palette.bg)
        }

        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(8), dp(8), dp(8))
        }
        val cancel = Ui.text(this, "取消", 14f, palette.textDim, bold = true).apply {
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(8), dp(12), dp(8))
            setOnClickListener { finish() }
        }
        top.addView(cancel)
        val titleWrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
        }
        titleWrap.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        titleWrap.addView(Ui.text(this, if (addingAccount) "添加腾讯文档账号" else "登录腾讯文档", 16f, palette.text, bold = true).apply {
            gravity = Gravity.CENTER
        })
        titleWrap.addView(Ui.text(this, if (addingAccount) "扫码添加新账号，已保存账号不受影响" else "扫码后自动完成授权", 10.5f, palette.textDim).apply {
            gravity = Gravity.CENTER
        })
        top.addView(titleWrap)
        val refresh = Ui.text(this, "刷新", 14f, palette.accent, bold = true).apply {
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(8), dp(12), dp(8))
            setOnClickListener {
                statusText.text = "正在刷新登录页…"
                startedAt = System.currentTimeMillis()
                interceptedCookie = ""
                if (!polling) {
                    polling = true
                    handler.post(pollTask)
                }
                web.reload()
            }
        }
        top.addView(refresh)
        root.addView(top, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(58)))

        val statusRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(8))
            setBackgroundColor(palette.surfaceAlt)
        }
        progress = ProgressBar(this, null, android.R.attr.progressBarStyleSmall).apply {
            indeterminateTintList = android.content.res.ColorStateList.valueOf(palette.accent)
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(dp(16), dp(16)).apply { marginEnd = dp(8) }
        }
        statusRow.addView(progress)
        statusText = Ui.text(this, "请使用微信或 QQ 扫码登录", 12f, palette.textDim)
        statusText.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        statusRow.addView(statusText)
        root.addView(statusRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        web = WebView(this)
        web.setBackgroundColor(palette.bg)
        root.addView(web, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        val hint = Ui.text(
            this,
            "登录只用于读取你的腾讯文档 AI 会话；Cookie 经 Android Keystore 加密后仅保存在本机。",
            11f,
            palette.textDim,
        ).apply {
            gravity = Gravity.CENTER
            setPadding(dp(20), dp(10), dp(20), dp(14))
        }
        root.addView(hint, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        return root
    }

    private fun setupWebView() {
        val settings = web.settings
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.databaseEnabled = true
        settings.loadsImagesAutomatically = true
        settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
        settings.userAgentString = Tdocs.USER_AGENT
        settings.javaScriptCanOpenWindowsAutomatically = true
        settings.setSupportMultipleWindows(true)
        settings.cacheMode = WebSettings.LOAD_DEFAULT

        CookieManager.getInstance().apply {
            setAcceptCookie(true)
            setAcceptThirdPartyCookies(web, true)
        }

        web.webChromeClient = object : WebChromeClient() {
            override fun onCreateWindow(view: WebView?, isDialog: Boolean, isUserGesture: Boolean, resultMsg: android.os.Message?): Boolean {
                val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false
                transport.webView = web
                resultMsg.sendToTarget()
                return true
            }
        }

        web.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): android.webkit.WebResourceResponse? {
                try {
                    val uri = request?.url ?: return null
                    if (uri.host == "docs.qq.com") {
                        var cookie: String? = null
                        for ((key, value) in request.requestHeaders) {
                            if (key.equals("Cookie", ignoreCase = true)) {
                                cookie = value
                                break
                            }
                        }
                        if (!cookie.isNullOrBlank() && looksSignedIn(cookie)) interceptedCookie = cookie
                    }
                } catch (_: Exception) {
                }
                return null
            }

            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val uri = request?.url ?: return true
                val scheme = uri.scheme ?: return true
                if (scheme == "http" || scheme == "https") return false
                if (scheme == "weixin" || scheme == "mqq" || scheme == "weixin110") {
                    try {
                        startActivity(Intent(Intent.ACTION_VIEW, uri))
                    } catch (_: Exception) {
                    }
                }
                return true
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                injectStealth()
                if (!validating) setStatus("请使用微信或 QQ 扫码登录", busy = false)
            }
        }
    }

    private fun injectStealth() {
        val script = """
            (function(){
              try {
                Object.defineProperty(navigator,'webdriver',{get:function(){return false}});
                if (!window.chrome) { window.chrome = { runtime: {} }; }
              } catch (e) {}
            })();
        """.trimIndent()
        web.evaluateJavascript(script, null)
    }

    private fun pollCookie() {
        if (validating || destroyed) return
        if (System.currentTimeMillis() - startedAt > 12 * 60 * 1000L) {
            setStatus("等待超时，请点击刷新后重新扫码", busy = false)
            return
        }
        val managerCookie = try {
            val manager = CookieManager.getInstance()
            mergeCookieStrings(
                manager.getCookie(Tdocs.LOGIN_URL).orEmpty(),
                manager.getCookie(Tdocs.BASE_URL).orEmpty(),
            )
        } catch (_: Exception) {
            ""
        }
        // CookieManager 优先，避免早期拦截到的匿名/过期 Cookie 覆盖刚登录的新会话；
        // 请求拦截仅用于补齐 HttpOnly Cookie 与当前域的 TOK。
        val cookie = mergeCookieStrings(managerCookie, interceptedCookie)
        if (cookie.isBlank() || !looksSignedIn(cookie)) return
        if (cookie == lastTriedCookie && System.currentTimeMillis() - lastFailureAt < 6_000L) return
        lastTriedCookie = cookie
        validate(cookie)
    }

    private fun looksSignedIn(cookie: String): Boolean {
        val names = HashSet<String>()
        for (part in cookie.split(';')) {
            val name = part.substringBefore('=').trim()
            if (name.isNotEmpty()) names.add(name)
        }
        if (names.contains("DOC_SID") || names.contains("SID")) return true
        return names.contains("uid") && names.contains("uid_key")
    }

    private fun validate(rawCookie: String) {
        validating = true
        setStatus("检测到会话，正在校验账号…", busy = true)
        Thread {
            try {
                val credential = credentialOfCookieString(rawCookie)
                val profile = Api.profile(credential)
                val merged = credential.copy(uid = profile.uid)
                val existing = store.findByIdentity(profile.uid)
                val account = store.addOrUpdate(profile.nick.ifBlank { "腾讯文档账号" }, merged)
                // 新登录的账号立即成为当前账号，旧账号仍留在列表中，可随时切回。
                store.setActive(account.id)
                val total = store.all().size
                val successMessage = if (existing == null) "已添加第 $total 个账号并设为当前" else "账号已更新并设为当前"

                // 账号已经可靠落库，立即通知首页并关闭登录页。额度不是登录成功的必要条件，
                // 在后台补齐，避免慢接口把“正在校验”卡住几分钟。
                handler.post {
                    if (destroyed || isFinishing) return@post
                    validating = false
                    handler.removeCallbacks(pollTask)
                    CookieManager.getInstance().flush()
                    progress.visibility = View.GONE
                    statusText.text = successMessage
                    statusText.setTextColor(palette.success)
                    Ui.toast(this, successMessage)
                    setResult(RESULT_OK, Intent().putExtra("login", "ok").putExtra("account_id", account.id))
                    finish()
                }
                try {
                    val quota = Api.quota(merged)
                    store.updateQuota(account.id, quota)
                } catch (_: Exception) {
                    // 登录已成功，额度稍后可在账号页重试。
                }
            } catch (exception: UpstreamException) {
                showValidationFailure(exception.message ?: "登录状态校验失败")
            } catch (exception: Exception) {
                showValidationFailure(exception.message ?: "网络异常，请稍后重试")
            }
        }.start()
    }

    private fun showValidationFailure(message: String) {
        handler.post {
            if (destroyed || isFinishing) return@post
            validating = false
            lastFailureAt = System.currentTimeMillis()
            setStatus("校验未通过：$message（将自动重试）", busy = false)
        }
    }

    private fun setStatus(message: String, busy: Boolean) {
        statusText.text = message
        statusText.setTextColor(if (busy) palette.text else palette.textDim)
        progress.visibility = if (busy) View.VISIBLE else View.GONE
    }

    override fun onDestroy() {
        destroyed = true
        handler.removeCallbacksAndMessages(null)
        try {
            web.stopLoading()
            web.destroy()
        } catch (_: Exception) {
        }
        super.onDestroy()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    companion object {
        const val EXTRA_ADD_ACCOUNT = "add_account"
    }
}
