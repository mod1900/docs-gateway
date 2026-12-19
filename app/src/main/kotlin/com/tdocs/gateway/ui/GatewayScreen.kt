package com.tdocs.gateway.ui

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.tdocs.gateway.BuildConfig
import com.tdocs.gateway.MainActivity
import com.tdocs.gateway.core.J
import com.tdocs.gateway.core.JsonParser
import com.tdocs.gateway.core.ModelCatalog
import com.tdocs.gateway.core.ProviderModel
import com.tdocs.gateway.core.arrayItems
import com.tdocs.gateway.core.asIntOrNull
import com.tdocs.gateway.core.field
import com.tdocs.gateway.core.jbool
import com.tdocs.gateway.core.jobj
import com.tdocs.gateway.core.jstr
import com.tdocs.gateway.core.str
import com.tdocs.gateway.data.GatewayRuntime
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

class GatewayScreen(private val activity: MainActivity) : Screen {
    private val palette = activity.palette
    override val view: View = build()

    private lateinit var stateLabel: TextView
    private lateinit var stateSub: TextView
    private lateinit var power: PowerButtonView
    private lateinit var statTotal: TextView
    private lateinit var statSuccess: TextView
    private lateinit var statFailure: TextView
    private lateinit var statActive: TextView
    private lateinit var errorText: TextView
    private lateinit var baseValue: TextView
    private lateinit var heroAddress: TextView
    private lateinit var keyValue: TextView
    private lateinit var lanHint: TextView
    private lateinit var accountBanner: LinearLayout
    private lateinit var accountBannerText: TextView
    private lateinit var accountBannerButton: TextView
    private lateinit var testInput: EditText
    private lateinit var testStatus: TextView
    private lateinit var testOutput: TextView
    private lateinit var sendButton: TextView
    private lateinit var stopButton: TextView
    private lateinit var newChatButton: TextView
    private var forceNewTestConversation = false

    private var keyVisible = false
    private var testThread: Thread? = null
    private var testConnection: HttpURLConnection? = null
    private var testCancelled = false

    private fun build(): View {
        val scroll = ScrollView(activity).apply {
            isFillViewport = true
            setBackgroundColor(palette.bg)
            clipToPadding = false
        }
        val column = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(activity.dp(16), activity.dp(12), activity.dp(16), activity.dp(24))
        }
        scroll.addView(column, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        column.addView(buildHero(), matchWrap(bottom = 12))
        column.addView(buildAccountBanner(), matchWrap(bottom = 12))
        column.addView(buildConnection(), matchWrap(bottom = 12))
        column.addView(buildModels(), matchWrap(bottom = 12))
        column.addView(buildSelfTest(), matchWrap(bottom = 12))
        return scroll
    }

    private fun matchWrap(bottom: Int = 0, top: Int = 0): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = activity.dp(bottom)
            topMargin = activity.dp(top)
        }

    private fun buildHero(): View {
        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(palette.heroStart, palette.heroEnd)).apply {
                cornerRadius = activity.dp(22).toFloat()
            }
            setPadding(activity.dp(20), activity.dp(18), activity.dp(20), activity.dp(16))
        }

        val topRow = Ui.row(activity)
        val overline = Ui.text(activity, "LOCAL OPENAI GATEWAY", 9.5f, Ui.withAlpha(Color.WHITE, 0.62f), bold = true).apply {
            letterSpacing = 0.14f
        }
        topRow.addView(overline)
        topRow.addView(View(activity).apply { layoutParams = LinearLayout.LayoutParams(0, 1, 1f) })
        power = PowerButtonView(activity, palette).apply {
            onToggle = { activity.toggleGateway() }
        }
        topRow.addView(power)
        card.addView(topRow)

        stateLabel = Ui.text(activity, "已停止", 30f, Color.WHITE, bold = true)
        card.addView(stateLabel, matchWrap(bottom = 2))
        stateSub = Ui.text(activity, "本机网关未运行", 12f, Ui.withAlpha(Color.WHITE, 0.72f))
        card.addView(stateSub, matchWrap(bottom = 12))

        val addressRow = Ui.row(activity)
        addressRow.background = Ui.rounded(Ui.withAlpha(Color.WHITE, 0.10f), 10, activity)
        addressRow.setPadding(activity.dp(10), activity.dp(7), activity.dp(6), activity.dp(7))
        val address = Ui.text(activity, "http://127.0.0.1:8787/v1", 12f, Color.WHITE, mono = true)
        address.maxLines = 1
        address.ellipsize = TextUtils.TruncateAt.END
        address.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        addressRow.addView(address)
        val copyIcon = Ui.iconButton(activity, palette, com.tdocs.gateway.R.drawable.ic_copy, 30, Ui.withAlpha(Color.WHITE, 0.85f)).apply {
            setOnClickListener {
                Ui.copy(activity, "Base URL", "http://127.0.0.1:${activity.config.port}/v1")
            }
        }
        addressRow.addView(copyIcon)
        heroAddress = address
        card.addView(addressRow, matchWrap(bottom = 14))

        val divider = View(activity).apply { setBackgroundColor(Ui.withAlpha(Color.WHITE, 0.16f)) }
        card.addView(divider, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, activity.dp(1)).apply {
            bottomMargin = activity.dp(12)
        })

        val stats = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
        statTotal = addStat(stats, "请求")
        statSuccess = addStat(stats, "成功")
        statFailure = addStat(stats, "失败")
        statActive = addStat(stats, "并发")
        card.addView(stats)

        errorText = Ui.text(activity, "", 11.5f, Ui.withAlpha(Color.WHITE, 0.85f)).apply {
            visibility = View.GONE
            setPadding(0, activity.dp(10), 0, 0)
        }
        card.addView(errorText)
        return card
    }

    private fun addStat(parent: LinearLayout, label: String): TextView {
        val wrap = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val value = Ui.text(activity, "0", 18f, Color.WHITE, bold = true)
        wrap.addView(value)
        wrap.addView(Ui.text(activity, label, 10f, Ui.withAlpha(Color.WHITE, 0.58f)))
        parent.addView(wrap)
        return value
    }

    private fun buildAccountBanner(): View {
        accountBanner = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = Ui.shape(Ui.withAlpha(palette.warning, 0.12f), 14, Ui.withAlpha(palette.warning, 0.30f), activity)
            setPadding(activity.dp(14), activity.dp(10), activity.dp(10), activity.dp(10))
            visibility = View.GONE
        }
        val left = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        accountBannerText = Ui.text(activity, "", 12.5f, palette.text, bold = true)
        left.addView(accountBannerText)
        left.addView(Ui.text(activity, "没有可用账号时，所有请求都会返回 401", 10.5f, palette.textDim))
        accountBanner.addView(left)
        accountBannerButton = Ui.button(activity, palette, "去登录", primary = false, compact = true).apply {
            setOnClickListener { activity.openLogin() }
        }
        accountBanner.addView(accountBannerButton)
        return accountBanner
    }

    private fun buildConnection(): View {
        val card = Ui.card(activity, palette)
        val header = Ui.row(activity)
        header.addView(Ui.text(activity, "连接信息", 16f, palette.text, bold = true))
        header.addView(View(activity).apply { layoutParams = LinearLayout.LayoutParams(0, 1, 1f) })
        header.addView(Ui.pill(activity, palette, "OpenAI 兼容", palette.accent))
        card.addView(header, matchWrap(bottom = 14))

        card.addView(Ui.labelSection(activity, palette, "BASE URL"), matchWrap(bottom = 5))
        val baseRow = Ui.row(activity)
        baseValue = Ui.text(activity, "http://127.0.0.1:8787/v1", 12.5f, palette.text, mono = true)
        baseValue.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        baseRow.addView(baseValue)
        baseRow.addView(Ui.iconButton(activity, palette, com.tdocs.gateway.R.drawable.ic_copy, 34, palette.accent).apply {
            setOnClickListener { Ui.copy(activity, "Base URL", baseValue.text.toString()) }
        })
        card.addView(baseRow, matchWrap(bottom = 12))

        card.addView(Ui.labelSection(activity, palette, "API KEY"), matchWrap(bottom = 5))
        val keyRow = Ui.row(activity)
        keyValue = Ui.text(activity, "", 12.5f, palette.text, mono = true)
        keyValue.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        keyRow.addView(keyValue)
        keyRow.addView(Ui.iconButton(activity, palette, com.tdocs.gateway.R.drawable.ic_eye, 34, palette.textDim).apply {
            setOnClickListener {
                keyVisible = !keyVisible
                renderKey()
            }
        })
        keyRow.addView(Ui.iconButton(activity, palette, com.tdocs.gateway.R.drawable.ic_copy, 34, palette.accent).apply {
            setOnClickListener { Ui.copy(activity, "API Key", activity.config.apiKey) }
        })
        card.addView(keyRow, matchWrap(bottom = 12))

        val actions = Ui.row(activity)
        actions.addView(Ui.button(activity, palette, "复制配置", primary = true, compact = true).apply {
            setOnClickListener {
                val json = "{\n  \"base_url\": \"${baseValue.text}\",\n  \"api_key\": \"${activity.config.apiKey}\"\n}"
                Ui.copy(activity, "配置", json)
            }
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = activity.dp(8) })
        actions.addView(Ui.button(activity, palette, "复制 curl", primary = false, compact = true).apply {
            setOnClickListener { Ui.copy(activity, "curl 示例", activity.curlSnippet()) }
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        card.addView(actions, matchWrap(bottom = 10))

        lanHint = Ui.text(activity, "", 11f, palette.textDim)
        card.addView(lanHint)
        return card
    }

    private fun buildModels(): View {
        val card = Ui.card(activity, palette)
        val header = Ui.row(activity)
        header.addView(Ui.text(activity, "模型", 16f, palette.text, bold = true))
        header.addView(View(activity).apply { layoutParams = LinearLayout.LayoutParams(0, 1, 1f) })
        header.addView(Ui.pill(activity, palette, "3 个", palette.textDim))
        card.addView(header, matchWrap(bottom = 4))

        for ((index, model) in ModelCatalog.models.withIndex()) {
            if (index > 0) card.addView(Ui.divider(activity, palette, 10, 10))
            card.addView(modelRow(model))
        }
        card.addView(Ui.text(
            activity,
            "默认 hy4-flash-free 走免费通道；两个 Deepseek 模型按腾讯文档积分计费。",
            11f,
            palette.textDim,
        ), matchWrap(top = 8))
        return card
    }

    private fun modelRow(model: ProviderModel): View {
        val row = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
        val left = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        left.addView(Ui.text(activity, model.displayName, 14f, palette.text, bold = true))
        left.addView(Ui.text(activity, model.id, 10.5f, palette.textDim, mono = true))
        left.addView(Ui.text(
            activity,
            contextText(model) + " · 输出 " + compactNumber(model.outputLimit),
            10.5f,
            palette.textDim,
        ))
        row.addView(left)

        val chips = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.END
        }
        val first = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.END }
        if (model.reasoning) first.addView(Ui.pill(activity, palette, "推理", palette.accent).apply {
            setPadding(activity.dp(7), activity.dp(3), activity.dp(7), activity.dp(3))
        })
        if (model.image) first.addView(Ui.pill(activity, palette, "图片", palette.success).apply {
            setPadding(activity.dp(7), activity.dp(3), activity.dp(7), activity.dp(3))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { marginStart = activity.dp(4) }
        })
        chips.addView(first)
        if (model.toolcall) chips.addView(Ui.pill(activity, palette, "工具", palette.warning).apply {
            setPadding(activity.dp(7), activity.dp(3), activity.dp(7), activity.dp(3))
            (layoutParams as? LinearLayout.LayoutParams)?.topMargin = activity.dp(4)
        })
        row.addView(chips)
        return row
    }

    private fun contextText(model: ProviderModel): String = compactNumber(model.contextLimit) + " 上下文"

    private fun compactNumber(value: Int): String = when {
        value >= 1_000_000 -> (value / 1_000_000f).let { if (it == it.toInt().toFloat()) "${it.toInt()}M" else String.format(Locale.US, "%.1fM", it) }
        value >= 1_000 -> (value / 1_000f).let { if (it == it.toInt().toFloat()) "${it.toInt()}K" else String.format(Locale.US, "%.1fK", it) }
        else -> value.toString()
    }

    private fun buildSelfTest(): View {
        val card = Ui.card(activity, palette)
        val header = Ui.row(activity)
        header.addView(Ui.text(activity, "自测", 16f, palette.text, bold = true))
        header.addView(View(activity).apply { layoutParams = LinearLayout.LayoutParams(0, 1, 1f) })
        header.addView(Ui.pill(activity, palette, "真实请求", palette.warning))
        card.addView(header, matchWrap(bottom = 6))
        card.addView(Ui.text(
            activity,
            "从本机发起一次流式对话，验证 HTTP 服务、账号与上游链路。会消耗一次真实额度。",
            11.5f,
            palette.textDim,
        ), matchWrap(bottom = 10))

        testInput = Ui.editText(activity, palette, "输入测试内容，例如：用一句话介绍你自己")
        card.addView(testInput, matchWrap(bottom = 8))

        val buttons = Ui.row(activity)
        sendButton = Ui.button(activity, palette, "发送测试", primary = true, compact = true).apply {
            setOnClickListener { sendTest() }
        }
        buttons.addView(sendButton, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = activity.dp(8) })
        stopButton = Ui.button(activity, palette, "停止", primary = false, compact = true).apply {
            isEnabled = false
            alpha = 0.5f
            setOnClickListener { cancelTest() }
        }
        buttons.addView(stopButton, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = activity.dp(8) })
        newChatButton = Ui.button(activity, palette, "新对话", primary = false, compact = true).apply {
            setOnClickListener { startNewTestConversation() }
        }
        buttons.addView(newChatButton, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        card.addView(buttons, matchWrap(bottom = 10))

        testStatus = Ui.text(activity, "尚未测试", 11f, palette.textDim)
        card.addView(testStatus, matchWrap(bottom = 6))

        val console = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.rounded(if (palette.dark) palette.surfaceAlt else 0xFF0E1420.toInt(), 12, activity)
            setPadding(activity.dp(12), activity.dp(10), activity.dp(12), activity.dp(10))
        }
        console.addView(Ui.text(activity, "OUTPUT", 9f, Ui.withAlpha(Color.WHITE, 0.45f), bold = true).apply {
            letterSpacing = 0.12f
        })
        testOutput = Ui.text(activity, "输出会显示在这里。", 12f, 0xFFD7E3FF.toInt(), mono = true, lineSpacing = 1.25f).apply {
            setTextIsSelectable(true)
            minHeight = activity.dp(56)
        }
        console.addView(testOutput, matchWrap(top = 6))
        card.addView(console)
        return card
    }

    override fun refresh() {
        val state = GatewayRuntime.state
        val running = state.running
        stateLabel.text = if (running) "运行中" else "已停止"
        stateSub.text = when {
            running -> "本地服务已就绪 · 端口 ${state.port} · ${if (state.lan) "局域网" else "仅本机"}"
            state.lastError.isNotEmpty() -> state.lastError
            else -> "点击右侧按钮启动本地服务"
        }
        power.running = running
        if (running) stateLabel.setTextColor(Color.WHITE) else stateLabel.setTextColor(Ui.withAlpha(Color.WHITE, 0.92f))

        val port = if (state.port > 0) state.port else activity.config.port
        baseValue.text = "http://127.0.0.1:$port/v1"
        heroAddress.text = "http://127.0.0.1:$port/v1"
        renderKey()

        val lan = activity.config.lanAccess
        lanHint.text = if (lan) {
            val ip = activity.lanAddress()
            "局域网已开启 · 同一 Wi-Fi 下可用 http://${ip ?: "手机 IP"}:$port/v1"
        } else {
            "仅监听 127.0.0.1 · 可在「设置」开启局域网访问"
        }
        lanHint.setTextColor(if (lan) palette.accent else palette.textDim)

        val account = activity.accounts.active()
        val usable = activity.accounts.usable()
        val total = activity.accounts.all().size
        when {
            account == null -> {
                accountBanner.visibility = View.VISIBLE
                accountBannerText.text = "还没有腾讯文档账号"
                accountBannerText.setTextColor(palette.warning)
                accountBannerButton.text = "去登录"
            }
            usable == null -> {
                accountBanner.visibility = View.VISIBLE
                accountBannerText.text = if (total > 1) "$total 个账号都已失效，请重新登录" else "账号「${account.name}」登录已失效"
                accountBannerText.setTextColor(palette.danger)
                accountBannerButton.text = "重新登录"
            }
            account.expired -> {
                // 当前账号失效但还有其他可用账号：网关已自动切到可用账号。
                accountBanner.visibility = View.VISIBLE
                accountBannerText.text = "「${account.name}」已失效，当前改用「${usable.name}」"
                accountBannerText.setTextColor(palette.warning)
                accountBannerButton.text = "添加账号"
            }
            else -> accountBanner.visibility = View.GONE
        }

        val stats = GatewayRuntime.engine?.stats?.snapshot()
        statTotal.text = (stats?.total ?: 0L).toString()
        statSuccess.text = (stats?.success ?: 0L).toString()
        statFailure.text = (stats?.failure ?: 0L).toString()
        statActive.text = (stats?.active ?: 0).toString()

        if (state.lastError.isNotEmpty() && !running) {
            errorText.text = state.lastError
            errorText.visibility = View.VISIBLE
        } else {
            errorText.visibility = View.GONE
        }
    }

    private fun renderKey() {
        val key = activity.config.apiKey
        keyValue.text = if (keyVisible) key else {
            if (key.length <= 12) key else key.take(5) + "••••••••" + key.takeLast(4)
        }
    }

    private fun sendTest() {
        if (!GatewayRuntime.state.running) {
            Ui.toast(activity, "请先启动网关")
            return
        }
        if (testThread?.isAlive == true) return
        val content = testInput.text.toString().trim().ifEmpty { "用一句话介绍你自己" }
        testOutput.text = ""
        testStatus.text = "连接本地网关…"
        testStatus.setTextColor(palette.textDim)
        sendButton.isEnabled = false
        sendButton.alpha = 0.5f
        stopButton.isEnabled = true
        stopButton.alpha = 1f

        val port = GatewayRuntime.state.port.takeIf { it > 0 } ?: activity.config.port
        val startNew = forceNewTestConversation
        forceNewTestConversation = false
        testCancelled = false
        testThread = Thread {
            val started = System.nanoTime()
            var firstTokenAt = 0L
            var outputChars = 0
            var reasoningChars = 0
            var promptTokens = 0
            var completionTokens = 0
            val builder = StringBuilder()
            var lastUiAt = 0L
            var finalStatus = ""
            var httpCode = 0
            try {
                val connection = URL("http://127.0.0.1:$port/v1/chat/completions").openConnection() as HttpURLConnection
                testConnection = connection
                connection.requestMethod = "POST"
                connection.connectTimeout = 15_000
                connection.readTimeout = 180_000
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json")
                connection.setRequestProperty("Authorization", "Bearer " + activity.config.apiKey)
                connection.setRequestProperty("Accept", "text/event-stream")
                if (startNew) connection.setRequestProperty("X-New-Conversation", "1")
                val body = jobj(
                    "model" to jstr(ModelCatalog.DEFAULT_MODEL),
                    "stream" to jbool(true),
                    "messages" to J.Arr(mutableListOf(jobj("role" to jstr("user"), "content" to jstr(content)))),
                ).toJson()
                connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                httpCode = connection.responseCode
                val conversationHeader = connection.getHeaderField("X-Tdocs-Conversation").orEmpty()
                if (httpCode !in 200..299) {
                    val errorBody = connection.errorStream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                    finalStatus = "HTTP $httpCode · " + errorSnippet(errorBody)
                } else {
                    BufferedReader(InputStreamReader(connection.inputStream, Charsets.UTF_8)).use { reader ->
                        var line = reader.readLine()
                        while (line != null) {
                            if (line.startsWith("data:")) {
                                val data = line.substring(5).trim()
                                if (data == "[DONE]") break
                                if (data.isNotEmpty()) {
                                    val payload = JsonParser.parseOrNull(data)
                                    val error = payload.field("error")
                                    if (error != null) {
                                        finalStatus = "上游错误 · " + error.str("message").ifBlank { data.take(160) }
                                        break
                                    }
                                    payload.field("usage")?.let { usage ->
                                        promptTokens = usage.field("prompt_tokens").asIntOrNull() ?: 0
                                        completionTokens = usage.field("completion_tokens").asIntOrNull() ?: 0
                                    }
                                    val choice = payload.field("choices").arrayItems().firstOrNull()
                                    val delta = choice.field("delta")
                                    val reasoning = delta.str("reasoning_content").ifEmpty { delta.str("reasoning") }
                                    val piece = delta.str("content")
                                    if (reasoning.isNotEmpty()) reasoningChars += reasoning.length
                                    if (piece.isNotEmpty()) {
                                        if (firstTokenAt == 0L) firstTokenAt = System.nanoTime()
                                        outputChars += piece.length
                                        builder.append(piece)
                                        val now = System.nanoTime()
                                        if (now - lastUiAt > 120_000_000L) {
                                            lastUiAt = now
                                            val snapshot = builder.toString()
                                            activity.runOnUiThread {
                                                testOutput.text = snapshot
                                                testStatus.text = "接收中 · 已输出 $outputChars 字"
                                            }
                                        }
                                    }
                                }
                            }
                            line = reader.readLine()
                        }
                    }
                    if (finalStatus.isEmpty()) {
                        val totalMs = (System.nanoTime() - started) / 1_000_000
                        val firstMs = if (firstTokenAt == 0L) 0 else (firstTokenAt - started) / 1_000_000
                        val suffix = buildString {
                            if (reasoningChars > 0) append(" · 推理 $reasoningChars 字")
                            if (completionTokens > 0) append(" · $promptTokens→$completionTokens tok")
                        }
                        val conversation = when (conversationHeader) {
                            "reused" -> " · 续用上一对话"
                            "new" -> " · 新建对话"
                            else -> ""
                        }
                        finalStatus = "HTTP 200$conversation · 首字 ${firstMs}ms · 总 ${"%.1f".format(Locale.US, totalMs / 1000f)}s · 输出 $outputChars 字" + suffix
                    }
                }
            } catch (exception: Exception) {
                finalStatus = "请求失败 · " + (exception.message ?: exception.javaClass.simpleName)
            } finally {
                try {
                    testConnection?.disconnect()
                } catch (_: Exception) {
                }
                testConnection = null
                val snapshot = builder.toString()
                val status = if (testCancelled) "已取消" else finalStatus
                activity.runOnUiThread {
                    testOutput.text = if (snapshot.isEmpty()) "（没有输出）" else snapshot
                    testStatus.text = status
                    testStatus.setTextColor(if (status.startsWith("HTTP 200")) palette.success else if (testCancelled) palette.textDim else palette.danger)
                    sendButton.isEnabled = true
                    sendButton.alpha = 1f
                    stopButton.isEnabled = false
                    stopButton.alpha = 0.5f
                }
            }
        }.also { it.start() }
    }

    private fun errorSnippet(raw: String): String {
        if (raw.isBlank()) return "无响应体"
        val parsed = JsonParser.parseOrNull(raw)
        val message = parsed.field("error").str("message")
        if (message.isNotEmpty()) return message.take(240)
        return raw.trim().take(240)
    }

    private fun startNewTestConversation() {
        forceNewTestConversation = true
        Ui.toast(activity, "下一条消息将新建对话")
        testStatus.text = "下一条消息将新建对话（当前是续聊）"
        testStatus.setTextColor(palette.textDim)
    }

    private fun cancelTest() {
        testCancelled = true
        try {
            testConnection?.disconnect()
        } catch (_: Exception) {
        }
        testConnection = null
        testStatus.text = "已取消"
        testStatus.setTextColor(palette.textDim)
        sendButton.isEnabled = true
        sendButton.alpha = 1f
        stopButton.isEnabled = false
        stopButton.alpha = 0.5f
    }

    override fun release() {
        cancelTest()
    }
}
