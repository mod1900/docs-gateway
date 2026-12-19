package com.tdocs.gateway.ui

import android.app.AlertDialog
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.tdocs.gateway.MainActivity
import com.tdocs.gateway.R
import com.tdocs.gateway.core.GatewayLog
import com.tdocs.gateway.data.GatewayRuntime
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class LogsScreen(private val activity: MainActivity) : Screen {
    private val palette = activity.palette
    override val view: View = build()

    private lateinit var list: LinearLayout
    private lateinit var countPill: TextView
    private lateinit var empty: TextView
    private var signature = ""
    private var filter = 0
    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.US)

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

        val header = Ui.row(activity)
        header.addView(Ui.text(activity, "日志", 20f, palette.text, bold = true))
        header.addView(View(activity).apply { layoutParams = LinearLayout.LayoutParams(0, 1, 1f) })
        countPill = Ui.pill(activity, palette, "0 条", palette.textDim)
        header.addView(countPill)
        header.addView(Ui.iconButton(activity, palette, R.drawable.ic_trash, 36, palette.textDim).apply {
            setOnClickListener { clearDialog() }
            contentDescription = "清空日志"
        })
        column.addView(header, matchWrap(bottom = 10))

        val recordRow = Ui.row(activity)
        recordRow.addView(Ui.text(activity, "记录请求日志", 13f, palette.text, bold = true))
        recordRow.addView(View(activity).apply { layoutParams = LinearLayout.LayoutParams(0, 1, 1f) })
        recordRow.addView(Ui.switch(activity, palette, activity.config.recordLogs) { checked ->
            activity.config.recordLogs = checked
            if (!checked) Ui.toast(activity, "已暂停记录新日志")
        })
        column.addView(recordRow, matchWrap(bottom = 8))

        val filters = Ui.row(activity)
        val filterLabels = listOf("全部", "成功", "失败")
        for (i in filterLabels.indices) {
            val chip = Ui.pill(activity, palette, filterLabels[i], if (filter == i) palette.accent else palette.textDim).apply {
                setPadding(activity.dp(14), activity.dp(7), activity.dp(14), activity.dp(7))
                isClickable = true
                setOnClickListener {
                    filter = i
                    refreshChips(filters)
                    refreshIfNeeded(force = true)
                }
            }
            chip.layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { marginEnd = activity.dp(8) }
            filters.addView(chip)
        }
        column.addView(filters, matchWrap(bottom = 10))

        list = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        column.addView(list, matchWrap())

        empty = Ui.text(activity, "还没有请求日志。网关收到请求后会显示在这里。", 12f, palette.textDim).apply {
            gravity = android.view.Gravity.CENTER
            setPadding(0, activity.dp(28), 0, activity.dp(28))
            visibility = View.GONE
        }
        column.addView(empty, matchWrap())
        return scroll
    }

    private fun matchWrap(bottom: Int = 0): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = activity.dp(bottom)
        }

    private fun refreshChips(filters: LinearLayout) {
        val labels = listOf("全部", "成功", "失败")
        for (i in 0 until filters.childCount) {
            val chip = filters.getChildAt(i) as? TextView ?: continue
            val selected = filter == i
            chip.text = labels[i]
            chip.setTextColor(if (selected) palette.accent else palette.textDim)
            chip.background = Ui.rounded(
                Ui.withAlpha(if (selected) palette.accent else palette.textDim, if (selected) 0.16f else 0.07f),
                99,
                activity,
            )
        }
    }

    override fun refresh() {
        refreshIfNeeded(force = true)
    }

    override fun refreshIfNeeded() {
        refreshIfNeeded(force = false)
    }

    override fun refreshIfNeeded(force: Boolean) {
        val all = GatewayRuntime.logs.snapshot(120)
        val visible = when (filter) {
            1 -> all.filter { it.status in 200..299 }
            2 -> all.filter { it.status !in 200..299 }
            else -> all
        }
        countPill.text = "${visible.size} 条"
        val next = buildString {
            append(filter)
            for (log in visible) append('|').append(log.at).append(log.status).append(log.completionTokens)
        }
        if (!force && next == signature) return
        signature = next
        list.removeAllViews()
        empty.visibility = if (visible.isEmpty()) View.VISIBLE else View.GONE
        if (visible.isEmpty()) return

        val card = Ui.card(activity, palette, padding = 0)
        for ((index, log) in visible.withIndex()) {
            if (index > 0) card.addView(Ui.divider(activity, palette, 0, 0).apply { })
            card.addView(logRow(log))
        }
        list.addView(card, matchWrap())
    }

    private fun logRow(log: GatewayLog): View {
        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(activity.dp(14), activity.dp(10), activity.dp(14), activity.dp(10))
        }
        val top = Ui.row(activity)
        top.addView(Ui.dot(activity, if (log.status in 200..299) palette.success else palette.danger, 7))
        top.addView(Ui.text(activity, log.model.ifBlank { "unknown" }, 12.5f, palette.text, bold = true).apply {
            setPadding(activity.dp(7), 0, 0, 0)
        })
        top.addView(View(activity).apply { layoutParams = LinearLayout.LayoutParams(0, 1, 1f) })
        top.addView(Ui.text(activity, timeFormat.format(Date(log.at)), 10.5f, palette.textDim, mono = true))
        row.addView(top)

        val detail = buildString {
            append(log.status)
            append(" · ")
            append(String.format(Locale.US, "%.1fs", log.durationMs / 1000f))
            if (log.promptTokens > 0 || log.completionTokens > 0) {
                append(" · ").append(log.promptTokens).append("→").append(log.completionTokens).append(" tok")
            }
            if (log.stream) append(" · 流式")
        }
        row.addView(Ui.text(activity, detail, 10.5f, if (log.status in 200..299) palette.textDim else palette.danger, mono = true).apply {
            setPadding(0, activity.dp(3), 0, 0)
        })
        if (log.preview.isNotBlank()) {
            row.addView(Ui.text(activity, log.preview, 11f, palette.textDim).apply {
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                setPadding(0, activity.dp(3), 0, 0)
            })
        }
        if (log.error.isNotBlank()) {
            row.addView(Ui.text(activity, log.error, 10.5f, palette.danger).apply {
                maxLines = 2
                ellipsize = android.text.TextUtils.TruncateAt.END
                setPadding(0, activity.dp(3), 0, 0)
            })
        }
        return row
    }

    private fun clearDialog() {
        AlertDialog.Builder(activity)
            .setTitle("清空日志")
            .setMessage("只会清空本机内存中的请求记录，不影响账号与设置。")
            .setPositiveButton("清空") { _, _ ->
                GatewayRuntime.logs.clear()
                refreshIfNeeded(force = true)
            }
            .setNegativeButton("取消", null)
            .show()
    }
}
