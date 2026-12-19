package com.mar.miwidget.ui.strip

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import androidx.core.graphics.createBitmap
import com.mar.miwidget.ui.Tone
import kotlin.math.roundToInt

internal data class QuotaBarSize(val heightDp: Float, val barDp: Float)

/**
 * 额度横向条位图（4×1 额度格，对照 docs/mockups/05 的「细条 + 时间进度竖线」）。
 * Glance 没有 Canvas，也没有 fillMaxWidth(fraction)，所以预渲染成位图交给 `Image`。
 *
 * - 填充 = 已用比例（圆头 + 浅→深横向渐变；颜色随 [Tone]：蓝 / 橙 / 红）；
 * - 竖线刻度 = 窗口已流逝比例所在位置（data.WindowScale.elapsedFraction：有起点用起止，否则按窗口名
 *   已过 = (now − 起点) / 窗口长）。填充走在刻度右边 = 用得比时间快（超速）；左边 = 富余；
 * - 底轨为半透明灰；刻度白芯 + 半透明深色描边，叠在浅/深色底板、蓝/橙/红填充上都清晰。
 *
 * 位图里无法使用 Palette 的 day/night ColorProvider，因此全部用深浅底都成立的中间色调，
 * 不依赖 uiMode，系统切换深浅色无需重绘。位图宽高比按 Image 实际显示比例（[render] 入参）生成，
 * Image 用 FillBounds 铺满格宽。
 */
object QuotaBar {

    /** 位图每 dp 的像素数（固定值，缩放由 ImageView 完成）。 */
    private const val PX_PER_DP = 4f

    /** 条厚度 / 位图高度（dp）：刻度竖线比条上下各探出 2dp。 */
    const val BAR_DP = 6f
    const val HEIGHT_DP = 10f

    private val TRACK = 0x458E93A0

    /** [Tone] → 填充色（位图专用中间色调）。 */
    fun toneColor(t: Tone): Int = when (t) {
        Tone.RED -> 0xFFE54842.toInt()
        Tone.AMBER -> 0xFFCC7000.toInt()
        Tone.SEC -> 0xFF787E8C.toInt()
        Tone.BLUE, Tone.PRI -> 0xFF3377EB.toInt()
    }

    /**
     * @param widthDp 条在屏幕上的预估宽度（dp），决定位图宽高比，避免圆头被拉扁
     * @param used 填充 0..1，null = 只画底轨
     * @param elapsed 刻度位置 0..1，null = 不画刻度
     * @param fill 填充色（[toneColor]）
     */
    fun render(
        widthDp: Float,
        used: Float?,
        elapsed: Float?,
        fill: Int,
        heightDp: Float = HEIGHT_DP,
        barDp: Float = BAR_DP,
    ): Bitmap {
        val w = bitmapPixels(widthDp)
        val h = bitmapPixels(heightDp)
        val bmp = createBitmap(w, h)
        val c = Canvas(bmp)
        val barH = (barDp * PX_PER_DP).coerceIn(0f, h.toFloat())
        val top = (h - barH) / 2f
        val r = barH / 2f
        val p = Paint(Paint.ANTI_ALIAS_FLAG)

        p.color = TRACK
        c.drawRoundRect(RectF(0f, top, w.toFloat(), top + barH), r, r, p)

        val u = used?.coerceIn(0f, 1f)
        if (u != null && u > 0f) {
            val fw = (w * u).coerceAtLeast(barH).coerceAtMost(w.toFloat()) // 至少一个圆头宽
            p.color = Color.BLACK // 不透明：Paint 的 alpha 会调制 shader，不能沿用底轨的半透明色
            p.shader = LinearGradient(0f, 0f, fw, 0f, gradientStart(fill), fill, Shader.TileMode.CLAMP)
            c.drawRoundRect(RectF(0f, top, fw, top + barH), r, r, p)
            p.shader = null
        }

        val e = elapsed?.coerceIn(0f, 1f)
        if (e != null && w > 3f * PX_PER_DP) {
            // 刻度中心夹在 [1.5dp, w-1.5dp]，0%/100% 时不被裁切
            val half = 1.1f * PX_PER_DP
            val x = (w * e).coerceIn(half + 1f, w - half - 1f)
            p.color = Color.argb(0x73, 0, 0, 0) // 深色描边
            c.drawRoundRect(RectF(x - half - 1.2f, 0f, x + half + 1.2f, h.toFloat()), half, half, p)
            p.color = Color.WHITE // 白芯
            c.drawRoundRect(RectF(x - half + 0.6f, 1.2f, x + half - 0.6f, h - 1.2f), half, half, p)
        }
        return bmp
    }

    internal fun bitmapPixels(dp: Float): Int = (dp * PX_PER_DP).roundToInt().coerceAtLeast(1)

    internal fun gradientStart(fill: Int): Int {
        // 琥珀和灰更接近浅色面板亮度，减少提亮以保留 3:1 对比度。
        val amount = when (fill) {
            toneColor(Tone.AMBER) -> 0.045f
            toneColor(Tone.SEC) -> 0.10f
            else -> 0.14f
        }
        fun channel(shift: Int): Int {
            val value = (fill ushr shift) and 0xFF
            return (value + (255 - value) * amount).toInt() shl shift
        }
        return 0xFF000000.toInt() or channel(16) or channel(8) or channel(0)
    }
}
