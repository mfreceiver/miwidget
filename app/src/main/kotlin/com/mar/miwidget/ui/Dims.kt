package com.mar.miwidget.ui

import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import androidx.glance.LocalContext
import androidx.compose.runtime.Composable

/**
 * 字号夹紧（§2.3）：系统字体缩放实际放大不超过 1.15×。
 * 只读 `fontScale`，不读 uiMode（§9-9），不做 I/O。
 */
@Composable
fun fs(base: Float): TextUnit {
    val scale = LocalContext.current.resources.configuration.fontScale
    return (base / maxOf(1f, scale / 1.15f)).sp
}
