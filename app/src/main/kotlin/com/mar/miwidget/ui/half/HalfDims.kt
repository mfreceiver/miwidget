package com.mar.miwidget.ui.half

import androidx.compose.ui.unit.DpSize
import androidx.glance.appwidget.SizeMode
import com.mar.miwidget.ui.strip.QuotaBarSize

object HalfDims {
    // 40dp 高的宿主保留读数与状态行，较高时再绘制额度条。
    val sizeMode: SizeMode = SizeMode.Exact
}

internal class HalfLayout(size: DpSize, hasStatus: Boolean) {
    private val height = size.height.value
    private val short = height < 64f
    private val compactStatus = height < 76f && hasStatus

    val rootPadH = 4f
    val rootPadV = if (short || compactStatus) 2f else 4f
    // 窄竖条的圆角受宽度限制，额外纵向内缩以避开宿主外圆角。
    val railInsetV = 6f - rootPadV
    val panelPadH = 7f
    val panelPadV = when {
        height < 48f -> 0f
        short || compactStatus -> 1f
        height < 70f -> 2f
        else -> 3f
    }
    val gap = 5f
    val railWidth = if (size.width.value < 140f) 24f else 28f
    val panelWidth = size.width.value - (railWidth + 2 * rootPadH + gap + 2 + 2 * panelPadH)
    private val narrow = panelWidth < 96f
    private val veryShortWithStatus = height < 48f && compactStatus

    val nameFont = when {
        veryShortWithStatus -> 8.5f
        short || narrow || compactStatus -> 10f
        else -> 11f
    }
    val valueFont = when {
        veryShortWithStatus -> 9f
        height < 60f -> 11f
        short || narrow || compactStatus -> 11.5f
        else -> 12.5f
    }
    val statusFont = if (veryShortWithStatus) 8.5f else 9.5f
    val barSize = when {
        height < 58f -> null
        compactStatus && short -> QuotaBarSize(4f, 2.5f)
        compactStatus -> QuotaBarSize(6f, 4f)
        short -> QuotaBarSize(6.5f, 4.5f)
        else -> QuotaBarSize(8f, 5.5f)
    }
}
