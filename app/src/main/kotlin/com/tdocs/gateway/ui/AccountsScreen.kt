package com.tdocs.gateway.ui

import android.app.AlertDialog
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.tdocs.gateway.MainActivity
import com.tdocs.gateway.R
import com.tdocs.gateway.core.QuotaWindow
import com.tdocs.gateway.data.Account
import java.util.Locale

class AccountsScreen(private val activity: MainActivity) : Screen {
    private val palette = activity.palette
    override val view: View = build()

    private lateinit var list: LinearLayout
    private lateinit var countPill: TextView
    private lateinit var emptyCard: View
    private var signature = ""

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
        header.addView(Ui.text(activity, "账号", 20f, palette.text, bold = true))
        header.addView(View(activity).apply { layoutParams = LinearLayout.LayoutParams(0, 1, 1f) })
        countPill = Ui.pill(activity, palette, "0 个", palette.textDim)
        header.addView(countPill)
        header.addView(Ui.iconButton(activity, palette, R.drawable.ic_export, 36, palette.textDim).apply {
            setOnClickListener { activity.showExportDialog() }
            contentDescription = "导出账号"
        })
        column.addView(header, matchWrap(bottom = 12))

        column.addView(buildLoginCard(), matchWrap(bottom = 12))

        list = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        column.addView(list, matchWrap())

        emptyCard = buildEmpty().apply { visibility = View.GONE }
        column.addView(emptyCard, matchWrap(top = 12))

        column.addView(
            Ui.text(activity, "Cookie 使用 Android Keystore AES-GCM 加密，仅保存在本机；不会上传到第三方服务器。", 11f, palette.textDim),
            matchWrap(top = 16),
        )
        return scroll
    }

    private fun matchWrap(bottom: Int = 0, top: Int = 0): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = activity.dp(bottom)
            topMargin = activity.dp(top)
        }

    private fun buildLoginCard(): View {
        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = activity.dp(18).toFloat()
                setColor(Ui.withAlpha(palette.accent, if (palette.dark) 0.16f else 0.07f))
                setStroke(activity.dp(1), Ui.withAlpha(palette.accent, 0.28f))
            }
            setPadding(activity.dp(16), activity.dp(15), activity.dp(16), activity.dp(15))
        }
        val titleRow = Ui.row(activity)
        titleRow.addView(Ui.text(activity, "添加腾讯文档账号", 15.5f, palette.text, bold = true))
        titleRow.addView(View(activity).apply { layoutParams = LinearLayout.LayoutParams(0, 1, 1f) })
        titleRow.addView(Ui.pill(activity, palette, "扫码授权", palette.accent))
        card.addView(titleRow, matchWrap(bottom = 6))
        card.addView(Ui.text(
            activity,
            "每次添加都会先退出网页当前会话，可扫码登录不同腾讯文档账号；已保存账号互不影响，登录后自动切换到新账号。",
            11.5f,
            palette.textDim,
        ), matchWrap(bottom = 12))

        val buttons = Ui.row(activity)
        buttons.addView(Ui.button(activity, palette, "添加账号", primary = true).apply {
            setOnClickListener { activity.openLogin() }
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = activity.dp(8) })
        buttons.addView(Ui.button(activity, palette, "导入 JSON", primary = false).apply {
            setOnClickListener { activity.showImportDialog() }
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        card.addView(buttons)
        return card
    }

    private fun buildEmpty(): View {
        val card = Ui.card(activity, palette, padding = 22)
        card.gravity = Gravity.CENTER
        card.addView(Ui.text(activity, "还没有账号", 15f, palette.text, bold = true).apply {
            gravity = Gravity.CENTER
        })
        card.addView(Ui.text(activity, "点「添加账号」扫码登录，可依次添加多个腾讯文档账号。", 11.5f, palette.textDim).apply {
            gravity = Gravity.CENTER
            setPadding(0, activity.dp(4), 0, 0)
        })
        return card
    }

    override fun refresh() {
        refreshIfNeeded(force = true)
    }

    override fun refreshIfNeeded() {
        refreshIfNeeded(force = false)
    }

    override fun refreshIfNeeded(force: Boolean) {
        val all = activity.accounts.all()
        countPill.text = "${all.size} 个"
        val next = buildString {
            append(activity.accounts.activeId())
            for (account in all) {
                append('|').append(account.id).append(account.name).append(account.plan)
                append(account.balance).append(account.quotaJson).append(account.expired)
            }
        }
        if (!force && next == signature) return
        signature = next
        list.removeAllViews()
        emptyCard.visibility = if (all.isEmpty()) View.VISIBLE else View.GONE
        for (account in all) {
            list.addView(buildAccountCard(account, account.id == activity.accounts.activeId()), matchWrap(bottom = 10))
        }
    }

    private fun buildAccountCard(account: Account, active: Boolean): View {
        val card = Ui.card(activity, palette)
        val header = Ui.row(activity)
        header.addView(Ui.dot(activity, if (account.expired) palette.danger else if (active) palette.accent else palette.textDim, 8))
        val name = Ui.text(activity, account.name.ifBlank { "腾讯文档账号" }, 15.5f, palette.text, bold = true).apply {
            setPadding(activity.dp(8), 0, 0, 0)
        }
        name.setOnLongClickListener {
            renameDialog(account)
            true
        }
        header.addView(name)
        if (active) {
            val pill = Ui.pill(activity, palette, "当前", palette.accent)
            pill.layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { marginStart = activity.dp(6) }
            header.addView(pill)
        }
        if (account.expired) {
            val pill = Ui.pill(activity, palette, "已失效", palette.danger)
            pill.layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { marginStart = activity.dp(6) }
            header.addView(pill)
        }
        header.addView(View(activity).apply { layoutParams = LinearLayout.LayoutParams(0, 1, 1f) })
        header.addView(Ui.iconButton(activity, palette, R.drawable.ic_trash, 34, palette.textDim).apply {
            setOnClickListener { deleteDialog(account) }
            contentDescription = "删除账号"
        })
        card.addView(header, matchWrap(bottom = 6))

        val meta = buildString {
            append("UID ").append(account.maskedUid().ifBlank { "未知" })
            if (account.plan.isNotBlank()) append(" · ").append(account.plan)
            if (account.uidKey.isNotBlank()) append(" · 会话加密")
        }
        card.addView(Ui.text(activity, meta, 11f, palette.textDim), matchWrap(bottom = 8))

        if (account.balance.isNotBlank()) {
            val balance = Ui.row(activity)
            balance.addView(Ui.text(activity, account.balance, 16f, palette.text, bold = true))
            balance.addView(Ui.text(activity, " 积分", 11f, palette.textDim).apply {
                setPadding(0, activity.dp(3), 0, 0)
            })
            card.addView(balance, matchWrap(bottom = 6))
        } else {
            card.addView(Ui.text(activity, "额度尚未读取", 12f, palette.textDim), matchWrap(bottom = 6))
        }

        for (window in account.quotaWindows()) {
            card.addView(windowRow(window), matchWrap(top = 6))
        }

        if (account.expired) {
            card.addView(Ui.text(activity, "登录已失效，请重新扫码登录此账号。", 11.5f, palette.danger), matchWrap(top = 8))
        }

        val actions = Ui.row(activity)
        actions.setPadding(0, activity.dp(10), 0, 0)
        if (!active) {
            actions.addView(Ui.button(activity, palette, "设为当前", primary = false, compact = true).apply {
                setOnClickListener {
                    if (activity.accounts.setActive(account.id)) {
                        refreshIfNeeded(force = true)
                        Ui.toast(activity, "已切换到 ${account.name}")
                    }
                }
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = activity.dp(6) })
        }
        actions.addView(Ui.button(activity, palette, "刷新额度", primary = false, compact = true).apply {
            setOnClickListener { activity.showQuotaDialog(account.id) }
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = activity.dp(6) })
        actions.addView(Ui.button(activity, palette, if (account.expired) "重新登录" else "重命名", primary = false, compact = true).apply {
            setOnClickListener {
                if (account.expired) activity.openLogin() else renameDialog(account)
            }
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        card.addView(actions)
        return card
    }

    private fun windowRow(window: QuotaWindow): View {
        val wrap = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val row = Ui.row(activity)
        row.addView(Ui.text(activity, window.name, 11.5f, palette.textDim))
        row.addView(View(activity).apply { layoutParams = LinearLayout.LayoutParams(0, 1, 1f) })
        val detail: String
        val progress: Float?
        if (window.limit != null && window.limit > 0) {
            val usedFraction = when {
                window.used != null -> (window.used / 100.0).coerceIn(0.0, 1.0)
                window.amount != null -> (window.amount / window.limit).coerceIn(0.0, 1.0)
                else -> 0.0
            }
            val remaining = window.limit - (window.amount ?: (window.limit * usedFraction))
            detail = "剩余 ${format(remaining)} / ${format(window.limit)}"
            progress = usedFraction.toFloat()
        } else if (window.balance != null) {
            detail = "余额 ${window.balanceText ?: format(window.balance)}"
            progress = null
        } else {
            detail = window.balanceText ?: ""
            progress = null
        }
        row.addView(Ui.text(activity, detail, 11.5f, if (progress != null && progress > 0.85f) palette.danger else palette.text, bold = progress != null))
        wrap.addView(row)
        if (progress != null) {
            wrap.addView(MiniBarView(activity, palette).apply {
                this.progress = progress
                this.color = if (progress > 0.85f) palette.danger else if (progress > 0.6f) palette.warning else palette.accent
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, activity.dp(3)).apply {
                topMargin = activity.dp(4)
            })
        }
        return wrap
    }

    private fun renameDialog(account: Account) {
        val input = EditText(activity).apply {
            setText(account.name)
            setTextColor(palette.text)
            setHintTextColor(palette.textDim)
            setSingleLine(true)
            setPadding(activity.dp(10), activity.dp(8), activity.dp(10), activity.dp(8))
            background = Ui.shape(palette.surfaceAlt, 12, palette.line, activity)
        }
        val wrap = android.widget.FrameLayout(activity).apply {
            setPadding(activity.dp(20), activity.dp(6), activity.dp(20), 0)
            addView(input, android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        AlertDialog.Builder(activity)
            .setTitle("重命名账号")
            .setView(wrap)
            .setPositiveButton("保存") { _, _ ->
                val name = input.text.toString().trim()
                if (name.isNotEmpty()) {
                    activity.accounts.rename(account.id, name)
                    refreshIfNeeded(force = true)
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun deleteDialog(account: Account) {
        AlertDialog.Builder(activity)
            .setTitle("删除账号")
            .setMessage("确定删除「${account.name.ifBlank { account.uid }}」？本机保存的 Cookie 会一并删除。")
            .setPositiveButton("删除") { _, _ ->
                activity.accounts.remove(account.id)
                refreshIfNeeded(force = true)
                activity.refreshGatewayScreen()
                Ui.toast(activity, "账号已删除")
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun format(value: Double): String {
        if (value.isNaN() || value.isInfinite()) return "0"
        return if (value == value.toLong().toDouble()) {
            value.toLong().toString()
        } else {
            String.format(Locale.US, "%.2f", value).trimEnd('0').trimEnd('.')
        }
    }
}
