package com.tdocs.gateway.ui

import android.app.AlertDialog
import android.content.DialogInterface
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.tdocs.gateway.BuildConfig
import com.tdocs.gateway.MainActivity
import com.tdocs.gateway.R
import com.tdocs.gateway.data.GatewayRuntime

class SettingsScreen(private val activity: MainActivity) : Screen {
    private val palette = activity.palette
    override val view: View = build()

    private fun build(): View {
        val scroll = ScrollView(activity).apply {
            isFillViewport = true
            setBackgroundColor(palette.bg)
        }
        val column = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(activity.dp(16), activity.dp(12), activity.dp(16), activity.dp(24))
        }
        scroll.addView(column, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        column.addView(Ui.text(activity, "设置", 20f, palette.text, bold = true), matchWrap(bottom = 14))

        column.addView(section("服务"), matchWrap(bottom = 6))
        val serviceCard = Ui.card(activity, palette, padding = 0)
        serviceCard.addView(actionRow("端口", "本地 HTTP 监听端口", activity.config.port.toString()) {
            portDialog()
        })
        serviceCard.addView(Ui.divider(activity, palette, 0, 0))
        serviceCard.addView(switchRow(
            "局域网访问",
            if (activity.config.lanAccess) "同一 Wi-Fi 设备可连接（0.0.0.0）" else "仅本机 127.0.0.1 可连接",
            activity.config.lanAccess,
        ) { checked ->
            activity.config.lanAccess = checked
            if (GatewayRuntime.state.running) {
                activity.restartGateway()
                Ui.toast(activity, "正在重启网关…")
            }
        })
        serviceCard.addView(Ui.divider(activity, palette, 0, 0))
        serviceCard.addView(apiKeyRow())
        column.addView(serviceCard, matchWrap(bottom = 16))

        column.addView(section("运行"), matchWrap(bottom = 6))
        val runCard = Ui.card(activity, palette, padding = 0)
        runCard.addView(switchRow("开机自启", "设备重启后自动恢复网关", activity.config.autoStart) { checked ->
            activity.config.autoStart = checked
        })
        runCard.addView(Ui.divider(activity, palette, 0, 0))
        runCard.addView(switchRow("保持唤醒", "屏幕关闭时维持 CPU 与 Wi-Fi 活跃", activity.config.keepAwake) { checked ->
            activity.config.keepAwake = checked
            if (GatewayRuntime.state.running) Ui.toast(activity, "下次启动网关时生效")
        })
        runCard.addView(Ui.divider(activity, palette, 0, 0))
        runCard.addView(actionRow("上游空闲超时", "超过该时间没有新内容则中断", "${activity.config.idleTimeoutSec} 秒") {
            idleDialog()
        })
        runCard.addView(Ui.divider(activity, palette, 0, 0))
        runCard.addView(switchRow(
            "延续上下文",
            if (activity.config.continueConversation) "单条消息接到上一对话，不再每条都新建会话" else "每条消息独立开会话（不推荐）",
            activity.config.continueConversation,
        ) { checked ->
            activity.config.continueConversation = checked
            if (GatewayRuntime.state.running) {
                activity.restartGateway()
                Ui.toast(activity, "正在应用，重启网关…")
            }
        })
        runCard.addView(Ui.divider(activity, palette, 0, 0))
        runCard.addView(switchRow("记录请求日志", "仅在内存中保留最近 300 条", activity.config.recordLogs) { checked ->
            activity.config.recordLogs = checked
        })
        column.addView(runCard, matchWrap(bottom = 16))

        column.addView(section("关于"), matchWrap(bottom = 6))
        val aboutCard = Ui.card(activity, palette, padding = 0)
        aboutCard.addView(actionRow("版本", "文档网关 Android 原生版", "v" + BuildConfig.VERSION_NAME, chevron = false) {})
        aboutCard.addView(Ui.divider(activity, palette, 0, 0))
        aboutCard.addView(actionRow("检查更新", "应用内下载并安装新版本，保留账号与设置", "") {
            activity.checkUpdates(manual = true)
        })
        aboutCard.addView(Ui.divider(activity, palette, 0, 0))
        aboutCard.addView(actionRow("协议来源", "magpie-tdocs · 腾讯文档 agentgateway", "", chevron = false) {})
        aboutCard.addView(Ui.divider(activity, palette, 0, 0))
        val aboutBody = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(activity.dp(14), activity.dp(12), activity.dp(14), activity.dp(14))
        }
        aboutBody.addView(Ui.text(
            activity,
            "本应用把腾讯文档 AI 转换为 OpenAI 兼容接口，全部请求在本机完成，不上传账号或对话到第三方服务器。",
            11.5f,
            palette.textDim,
        ))
        aboutBody.addView(Ui.text(
            activity,
            "注意：使用个人账号 Cookie，频繁或异常调用可能触发上游风控；API Key 请仅自己使用，不要公开分享。",
            11.5f,
            palette.warning,
        ).apply { setPadding(0, activity.dp(8), 0, 0) })
        val aboutButtons = Ui.row(activity)
        aboutButtons.setPadding(0, activity.dp(12), 0, 0)
        aboutButtons.addView(Ui.button(activity, palette, "复制 curl 示例", primary = false, compact = true).apply {
            setOnClickListener { Ui.copy(activity, "curl 示例", activity.curlSnippet()) }
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = activity.dp(8) })
        aboutButtons.addView(Ui.button(activity, palette, "复制 API 配置", primary = false, compact = true).apply {
            setOnClickListener {
                val json = "{\n  \"base_url\": \"http://127.0.0.1:${activity.config.port}/v1\",\n  \"api_key\": \"${activity.config.apiKey}\"\n}"
                Ui.copy(activity, "API 配置", json)
            }
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        aboutBody.addView(aboutButtons)
        aboutCard.addView(aboutBody)
        column.addView(aboutCard, matchWrap(bottom = 20))

        column.addView(Ui.text(activity, "本地运行 · 无遥测 · 无云同步", 10.5f, palette.textDim).apply {
            gravity = Gravity.CENTER
        }, matchWrap())
        return scroll
    }

    private fun matchWrap(bottom: Int = 0): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = activity.dp(bottom)
        }

    private fun section(label: String): TextView = Ui.labelSection(activity, palette, label)

    private fun switchRow(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit): View {
        val row = baseRow(title, subtitle)
        row.addView(Ui.switch(activity, palette, checked, onChange))
        return row
    }

    private fun actionRow(title: String, subtitle: String, value: String, chevron: Boolean = true, onClick: () -> Unit): View {
        val row = baseRow(title, subtitle)
        row.isClickable = true
        row.setOnClickListener { onClick() }
        if (value.isNotEmpty()) {
            row.addView(Ui.text(activity, value, 12.5f, palette.textDim, mono = true).apply {
                setPadding(0, 0, activity.dp(6), 0)
            })
        }
        if (chevron) {
            row.addView(Ui.iconButton(activity, palette, R.drawable.ic_chevron, 28, palette.textDim))
        }
        return row
    }

    private fun baseRow(title: String, subtitle: String): LinearLayout {
        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(activity.dp(14), activity.dp(11), activity.dp(10), activity.dp(11))
        }
        val left = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        left.addView(Ui.text(activity, title, 14f, palette.text, bold = true))
        if (subtitle.isNotEmpty()) {
            left.addView(Ui.text(activity, subtitle, 11f, palette.textDim).apply {
                setPadding(0, activity.dp(2), 0, 0)
            })
        }
        row.addView(left)
        return row
    }

    private fun apiKeyRow(): View {
        val row = baseRow("API Key", maskKey(activity.config.apiKey))
        row.addView(Ui.iconButton(activity, palette, R.drawable.ic_copy, 34, palette.textDim).apply {
            setOnClickListener { Ui.copy(activity, "API Key", activity.config.apiKey) }
        })
        row.addView(Ui.iconButton(activity, palette, R.drawable.ic_refresh, 34, palette.textDim).apply {
            setOnClickListener { keyDialog() }
        })
        row.isClickable = true
        row.setOnClickListener { keyDialog() }
        return row
    }

    private fun maskKey(key: String): String = if (key.length <= 12) key else key.take(5) + "••••••" + key.takeLast(4)

    private fun portDialog() {
        val input = Ui.editText(activity, palette, "1024 - 65535", InputType.TYPE_CLASS_NUMBER).apply {
            setText(activity.config.port.toString())
        }
        val wrap = FrameLayout(activity).apply {
            setPadding(activity.dp(20), activity.dp(6), activity.dp(20), 0)
            addView(input, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        val dialog = AlertDialog.Builder(activity)
            .setTitle("监听端口")
            .setMessage("修改后会自动重启网关；已连接的客户端需要更新 Base URL。")
            .setView(wrap)
            .setPositiveButton("保存", null)
            .setNegativeButton("取消", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener {
                val value = input.text.toString().trim().toIntOrNull()
                if (value == null || value !in 1024..65535) {
                    Ui.toast(activity, "端口需在 1024 - 65535 之间")
                    return@setOnClickListener
                }
                activity.config.port = value
                dialog.dismiss()
                if (GatewayRuntime.state.running) {
                    activity.restartGateway()
                    Ui.toast(activity, "已切换到端口 $value，正在重启…")
                } else {
                    Ui.toast(activity, "端口已设为 $value")
                }
            }
        }
        dialog.show()
    }

    private fun idleDialog() {
        val input = Ui.editText(activity, palette, "30 - 180", InputType.TYPE_CLASS_NUMBER).apply {
            setText(activity.config.idleTimeoutSec.toString())
        }
        val wrap = FrameLayout(activity).apply {
            setPadding(activity.dp(20), activity.dp(6), activity.dp(20), 0)
            addView(input, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        val dialog = AlertDialog.Builder(activity)
            .setTitle("上游空闲超时")
            .setMessage("超过该时间没有收到新内容就中断请求，避免无限挂起。")
            .setView(wrap)
            .setPositiveButton("保存", null)
            .setNegativeButton("取消", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener {
                val value = input.text.toString().trim().toIntOrNull()
                if (value == null || value !in 30..180) {
                    Ui.toast(activity, "请输入 30 - 180 秒")
                    return@setOnClickListener
                }
                activity.config.idleTimeoutSec = value
                dialog.dismiss()
                if (GatewayRuntime.state.running) {
                    activity.restartGateway()
                    Ui.toast(activity, "超时已设为 $value 秒，正在重启…")
                } else {
                    Ui.toast(activity, "超时已设为 $value 秒")
                }
            }
        }
        dialog.show()
    }

    private fun keyDialog() {
        val key = activity.config.apiKey
        val textView = Ui.text(activity, key, 12f, palette.text, mono = true).apply {
            setTextIsSelectable(true)
            setPadding(activity.dp(4), activity.dp(6), activity.dp(4), activity.dp(6))
        }
        val wrap = FrameLayout(activity).apply {
            setPadding(activity.dp(20), 0, activity.dp(20), 0)
            addView(textView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        AlertDialog.Builder(activity)
            .setTitle("API Key")
            .setView(wrap)
            .setPositiveButton("复制") { _, _ -> Ui.copy(activity, "API Key", key) }
            .setNeutralButton("重新生成") { _, _ -> regenerateDialog() }
            .setNegativeButton("关闭", null)
            .show()
    }

    private fun regenerateDialog() {
        AlertDialog.Builder(activity)
            .setTitle("重新生成 API Key")
            .setMessage("所有已配置的客户端都会失效，需要用新 Key 重新配置。")
            .setPositiveButton("重新生成") { _, _ ->
                val key = activity.config.regenerateApiKey()
                Ui.copy(activity, "新 API Key", key)
                activity.refreshGatewayScreen()
                refresh()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    override fun refresh() {
        val parent = view as? ScrollView ?: return
        val fresh = build() as? ScrollView ?: return
        val column = fresh.getChildAt(0) as? LinearLayout ?: return
        fresh.removeView(column)
        parent.removeAllViews()
        parent.addView(column, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }
}
