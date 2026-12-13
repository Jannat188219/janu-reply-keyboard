package com.janu.reply

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.widget.TextView

/** Small helpers so every screen uses the same look (X blue on near-black, like the extension). */
object Ui {
    const val ACCENT = 0xFF1DA1F2.toInt()
    const val BG = 0xF2101418.toInt()
    const val CHIP_BG = 0x261DA1F2
    const val TEXT = Color.WHITE
    const val MUTED = 0xFF9AA4AE.toInt()

    fun dp(ctx: Context, v: Int): Int = (v * ctx.resources.displayMetrics.density).toInt()

    fun rounded(color: Int, radiusDp: Int, ctx: Context, strokeColor: Int? = null): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(ctx, radiusDp).toFloat()
            if (strokeColor != null) setStroke(dp(ctx, 1), strokeColor)
        }

    fun pill(ctx: Context, label: String, filled: Boolean): TextView = TextView(ctx).apply {
        text = label
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        setTextColor(if (filled) Color.WHITE else ACCENT)
        gravity = Gravity.CENTER
        val h = dp(ctx, 12)
        val v = dp(ctx, 7)
        setPadding(h, v, h, v)
        background = if (filled) rounded(ACCENT, 18, ctx) else rounded(CHIP_BG, 18, ctx, 0x4D1DA1F2)
        isClickable = true
        isFocusable = false
    }
}
