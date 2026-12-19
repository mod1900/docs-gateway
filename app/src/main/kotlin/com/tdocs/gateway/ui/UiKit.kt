package com.tdocs.gateway.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

class Palette(context: Context) {
    val dark: Boolean =
        (context.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES

    val bg: Int = if (dark) 0xFF0B0D12.toInt() else 0xFFF2F5FA.toInt()
    val surface: Int = if (dark) 0xFF131720.toInt() else 0xFFFFFFFF.toInt()
    val surfaceAlt: Int = if (dark) 0xFF1A2029.toInt() else 0xFFF7F9FC.toInt()
    val text: Int = if (dark) 0xFFE9EEF8.toInt() else 0xFF101726.toInt()
    val textDim: Int = if (dark) 0xFF8C99B0.toInt() else 0xFF68758D.toInt()
    val line: Int = if (dark) 0xFF232B38.toInt() else 0xFFE3E9F2.toInt()
    val accent: Int = if (dark) 0xFF79A2FF.toInt() else 0xFF2F6BFF.toInt()
    val accentSoft: Int = if (dark) 0xFF1B2740.toInt() else 0xFFE8EEFF.toInt()
    val success: Int = if (dark) 0xFF4ED6A0.toInt() else 0xFF16A36A.toInt()
    val danger: Int = if (dark) 0xFFFF7B7B.toInt() else 0xFFE5484D.toInt()
    val warning: Int = if (dark) 0xFFF0B35C.toInt() else 0xFFB86A00.toInt()
    val heroStart: Int = if (dark) 0xFF0F1B36.toInt() else 0xFF0E1B3D.toInt()
    val heroEnd: Int = if (dark) 0xFF1E3C86.toInt() else 0xFF2456D6.toInt()
    val heroText: Int = 0xFFFFFFFF.toInt()
}

private fun Context.dp(value: Int): Int =
    TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics).toInt()

object Ui {
    fun text(
        context: Context,
        content: String,
        sizeSp: Float,
        color: Int,
        bold: Boolean = false,
        mono: Boolean = false,
        lineSpacing: Float = 1.12f,
    ): TextView {
        val view = TextView(context)
        view.text = content
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
        view.setTextColor(color)
        val family = when {
            mono -> "monospace"
            bold -> "sans-serif-medium"
            else -> "sans-serif"
        }
        view.typeface = Typeface.create(family, Typeface.NORMAL)
        view.includeFontPadding = false
        view.setLineSpacing(0f, lineSpacing)
        return view
    }

    fun card(context: Context, palette: Palette, padding: Int = 16): LinearLayout {
        val layout = LinearLayout(context)
        layout.orientation = LinearLayout.VERTICAL
        layout.background = shape(palette.surface, 18, palette.line, context)
        layout.setPadding(context.dp(padding), context.dp(padding), context.dp(padding), context.dp(padding))
        return layout
    }

    fun shape(fill: Int, radiusDp: Int, stroke: Int? = null, context: Context): GradientDrawable {
        val drawable = GradientDrawable()
        drawable.cornerRadius = context.dp(radiusDp).toFloat()
        drawable.setColor(fill)
        if (stroke != null) drawable.setStroke(context.dp(1), stroke)
        return drawable
    }

    fun rounded(fill: Int, radiusDp: Int, context: Context): GradientDrawable {
        val drawable = GradientDrawable()
        drawable.cornerRadius = context.dp(radiusDp).toFloat()
        drawable.setColor(fill)
        return drawable
    }

    fun button(
        context: Context,
        palette: Palette,
        label: String,
        primary: Boolean = true,
        danger: Boolean = false,
        compact: Boolean = false,
    ): TextView {
        val view = text(context, label, if (compact) 12.5f else 14f, if (primary) Color.WHITE else if (danger) palette.danger else palette.text, bold = true)
        view.gravity = Gravity.CENTER
        view.setPadding(
            context.dp(if (compact) 12 else 16),
            context.dp(if (compact) 7 else 10),
            context.dp(if (compact) 12 else 16),
            context.dp(if (compact) 7 else 10),
        )
        val fill = when {
            primary -> palette.accent
            else -> if (palette.dark) palette.surfaceAlt else Color.TRANSPARENT
        }
        val content = shape(fill, 12, if (primary) null else palette.line, context)
        val rippleColor = ColorStateList.valueOf(
            withAlpha(if (primary) Color.WHITE else palette.accent, if (primary) 0.22f else 0.12f),
        )
        view.background = RippleDrawable(rippleColor, content, null)
        view.isClickable = true
        view.isFocusable = true
        return view
    }

    fun iconButton(context: Context, palette: Palette, iconRes: Int, sizeDp: Int = 38, tint: Int? = null): ImageView {
        val view = ImageView(context)
        val size = context.dp(sizeDp)
        view.layoutParams = LinearLayout.LayoutParams(size, size)
        view.setPadding(context.dp(9), context.dp(9), context.dp(9), context.dp(9))
        view.setImageResource(iconRes)
        view.setColorFilter(android.graphics.PorterDuffColorFilter(tint ?: palette.textDim, android.graphics.PorterDuff.Mode.SRC_IN))
        val content = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(if (palette.dark) palette.surfaceAlt else Color.TRANSPARENT)
        }
        view.background = RippleDrawable(
            ColorStateList.valueOf(withAlpha(palette.accent, 0.14f)),
            content,
            null,
        )
        view.isClickable = true
        return view
    }

    fun pill(context: Context, palette: Palette, text: String, color: Int): TextView {
        val view = text(context, text, 11f, color, bold = true)
        view.setPadding(context.dp(9), context.dp(4), context.dp(9), context.dp(4))
        view.background = rounded(withAlpha(color, if (palette.dark) 0.18f else 0.10f), 99, context)
        return view
    }

    fun dot(context: Context, color: Int, sizeDp: Int = 7): View {
        val view = View(context)
        val size = context.dp(sizeDp)
        view.layoutParams = LinearLayout.LayoutParams(size, size)
        view.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(color)
        }
        return view
    }

    fun divider(context: Context, palette: Palette, topMarginDp: Int = 12, bottomMarginDp: Int = 12): View {
        val view = View(context)
        view.layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, context.dp(1)).apply {
            topMargin = context.dp(topMarginDp)
            bottomMargin = context.dp(bottomMarginDp)
        }
        view.setBackgroundColor(palette.line)
        return view
    }

    fun spacer(context: Context, heightDp: Int): View {
        val view = View(context)
        view.layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, context.dp(heightDp))
        return view
    }

    fun hspacer(context: Context, widthDp: Int): View {
        val view = View(context)
        view.layoutParams = LinearLayout.LayoutParams(context.dp(widthDp), 1)
        return view
    }

    fun row(context: Context): LinearLayout {
        val layout = LinearLayout(context)
        layout.orientation = LinearLayout.HORIZONTAL
        layout.gravity = Gravity.CENTER_VERTICAL
        return layout
    }

    fun editText(context: Context, palette: Palette, hint: String, inputType: Int = android.text.InputType.TYPE_CLASS_TEXT): EditText {
        val view = EditText(context)
        view.hint = hint
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        view.setTextColor(palette.text)
        view.setHintTextColor(palette.textDim)
        view.inputType = inputType
        view.setSingleLine(true)
        view.background = shape(palette.surfaceAlt, 12, palette.line, context)
        view.setPadding(context.dp(12), context.dp(9), context.dp(12), context.dp(9))
        view.includeFontPadding = false
        return view
    }

    fun switch(context: Context, palette: Palette, checked: Boolean, onChange: (Boolean) -> Unit): android.widget.Switch {
        val view = android.widget.Switch(context)
        view.isChecked = checked
        val states = intArrayOf(android.R.attr.state_checked)
        view.thumbTintList = ColorStateList(
            arrayOf(states, intArrayOf()),
            intArrayOf(palette.accent, palette.textDim),
        )
        view.trackTintList = ColorStateList(
            arrayOf(states, intArrayOf()),
            intArrayOf(withAlpha(palette.accent, 0.38f), palette.line),
        )
        view.setOnCheckedChangeListener { _, value -> onChange(value) }
        return view
    }

    fun labelSection(context: Context, palette: Palette, label: String): TextView {
        val view = text(context, label, 11.5f, palette.textDim, bold = true)
        view.letterSpacing = 0.06f
        return view
    }

    fun copy(context: Context, label: String, value: String) {
        val manager = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        manager.setPrimaryClip(ClipData.newPlainText(label, value))
        if (Build.VERSION.SDK_INT <= 32) {
            Toast.makeText(context, "已复制$label", Toast.LENGTH_SHORT).show()
        } else {
            Toast.makeText(context, "已复制$label", Toast.LENGTH_SHORT).show()
        }
    }

    fun toast(context: Context, message: String) {
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
    }

    fun withAlpha(color: Int, alpha: Float): Int {
        val a = (alpha.coerceIn(0f, 1f) * 255).toInt()
        return Color.argb(a, Color.red(color), Color.green(color), Color.blue(color))
    }

    fun matchWidth(view: View): View {
        view.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        )
        return view
    }

    fun catchAll(block: () -> Unit) {
        try {
            block()
        } catch (_: Exception) {
        }
    }
}

class PowerButtonView(context: Context, private val palette: Palette) : View(context) {
    var running: Boolean = false
        set(value) {
            field = value
            invalidate()
        }
    var onToggle: (() -> Unit)? = null

    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val glyphPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val arcRect = RectF()
    private val glyphPath = Path()
    private var runningShader: android.graphics.Shader? = null
    private var stoppedShader: android.graphics.Shader? = null

    init {
        contentDescription = "启动或停止网关"
        isClickable = true
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val desired = (56 * resources.displayMetrics.density).toInt()
        setMeasuredDimension(desired, desired)
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val radius = minOf(width, height) / 2f - 3f
        fillPaint.shader = if (running) runningShader else stoppedShader
        canvas.drawCircle(cx, cy, radius, fillPaint)
        ringPaint.color = if (running) Ui.withAlpha(Color.WHITE, 0.35f) else palette.line
        ringPaint.strokeWidth = resources.displayMetrics.density * 1.1f
        canvas.drawCircle(cx, cy, radius, ringPaint)

        glyphPaint.color = if (running) Color.WHITE else palette.textDim
        glyphPaint.strokeWidth = resources.displayMetrics.density * 2f
        val arcSize = radius * 1.02f
        arcRect.set(cx - arcSize / 2, cy - arcSize / 2 + radius * 0.04f, cx + arcSize / 2, cy + arcSize / 2 + radius * 0.04f)
        canvas.drawArc(arcRect, -55f, 290f, false, glyphPaint)
        glyphPath.reset()
        glyphPath.moveTo(cx, cy - radius * 0.5f)
        glyphPath.lineTo(cx, cy - radius * 0.02f)
        canvas.drawPath(glyphPath, glyphPaint)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val cx = w / 2f
        val cy = h / 2f
        val radius = minOf(w, h) / 2f - 3f
        runningShader = android.graphics.LinearGradient(
            cx - radius, cy - radius, cx + radius, cy + radius,
            palette.accent,
            Ui.withAlpha(palette.accent, 0.55f),
            android.graphics.Shader.TileMode.CLAMP,
        )
        stoppedShader = android.graphics.LinearGradient(
            cx - radius, cy - radius, cx + radius, cy + radius,
            Ui.withAlpha(palette.textDim, 0.10f),
            Ui.withAlpha(palette.textDim, 0.04f),
            android.graphics.Shader.TileMode.CLAMP,
        )
    }

    override fun onTouchEvent(event: android.view.MotionEvent): Boolean {
        when (event.action) {
            android.view.MotionEvent.ACTION_DOWN -> animate().scaleX(0.94f).scaleY(0.94f).setDuration(90).start()
            android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                animate().scaleX(1f).scaleY(1f).setDuration(140).setInterpolator(DecelerateInterpolator()).start()
                if (event.action == android.view.MotionEvent.ACTION_UP) performClick()
            }
        }
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        onToggle?.invoke()
        return true
    }
}

class MiniBarView(context: Context, private val palette: Palette) : View(context) {
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = palette.line }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = palette.accent }

    var progress: Float = 0f
        set(value) {
            field = value.coerceIn(0f, 1f)
            invalidate()
        }

    var color: Int = palette.accent
        set(value) {
            field = value
            fillPaint.color = value
            invalidate()
        }

    init {
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (4 * resources.displayMetrics.density).toInt())
    }

    override fun onDraw(canvas: Canvas) {
        val h = height.toFloat()
        val r = h / 2f
        canvas.drawRoundRect(0f, 0f, width.toFloat(), h, r, r, trackPaint)
        val w = width.toFloat() * progress
        if (w > h) canvas.drawRoundRect(0f, 0f, w, h, r, r, fillPaint)
    }
}
