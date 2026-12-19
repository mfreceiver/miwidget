package com.mar.miwidget.ui.strip

import com.mar.miwidget.ui.Tone
import kotlin.math.pow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class QuotaBarTest {
    @Test
    fun `半dp尺寸映射到整数像素 保持条厚和显示高度之比`() {
        assertEquals(26, QuotaBar.bitmapPixels(6.5f))
        assertEquals(18, QuotaBar.bitmapPixels(4.5f))
        assertEquals(40, QuotaBar.bitmapPixels(QuotaBar.HEIGHT_DP))
        assertEquals(24, QuotaBar.bitmapPixels(QuotaBar.BAR_DP))
    }

    @Test
    fun `用量条渐变两端在深浅底板上均达到三比一`() {
        val fills = mapOf(
            Tone.BLUE to 0xFF3377EB.toInt(),
            Tone.PRI to 0xFF3377EB.toInt(),
            Tone.AMBER to 0xFFCC7000.toInt(),
            Tone.RED to 0xFFE54842.toInt(),
            Tone.SEC to 0xFF787E8C.toInt(),
        )
        for ((tone, expected) in fills) {
            val fill = QuotaBar.toneColor(tone)
            assertEquals(expected, fill)
            for (endpoint in listOf(fill, QuotaBar.gradientStart(fill))) {
                for (background in listOf(0xF1F3F8, 0x262A34)) {
                    val color = luminance(endpoint)
                    val base = luminance(background)
                    val ratio = (maxOf(color, base) + 0.05) / (minOf(color, base) + 0.05)
                    assertTrue("$tone 的渐变端点对比度为 $ratio", ratio >= 3)
                }
            }
        }
    }

    private fun luminance(rgb: Int): Double {
        fun component(shift: Int): Double {
            val srgb = ((rgb ushr shift) and 0xFF) / 255.0
            return if (srgb <= 0.04045) srgb / 12.92 else ((srgb + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * component(16) + 0.7152 * component(8) + 0.0722 * component(0)
    }
}
