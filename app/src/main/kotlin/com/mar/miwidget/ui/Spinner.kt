package com.mar.miwidget.ui

import android.widget.RemoteViews
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.Dp
import androidx.glance.GlanceModifier
import androidx.glance.LocalContext
import androidx.glance.appwidget.AndroidRemoteViews
import androidx.glance.layout.size
import com.mar.miwidget.R

/** 转圈配色：[ACCENT] = 图标 tint 色（btnTextOn）；[SEC] = 次要灰（textSec）。深浅色由 drawable / drawable-night 切换。 */
enum class SpinnerTone { ACCENT, SEC }

/**
 * 小组件转圈（正方形 [size]）。不用 Glance `CircularProgressIndicator`：它是系统默认粗环，
 * 缩到十几 dp 后又粗又糊；这里用自带的细环 + 彗尾渐变 ProgressBar（layout/widget_spinner_*），
 * 经 [AndroidRemoteViews] 嵌入，尺寸由 [size] 的外层容器约束（ProgressBar match_parent）。
 */
@Composable
fun Spinner(size: Dp, tone: SpinnerTone = SpinnerTone.ACCENT) {
    val ctx = LocalContext.current
    val layout = when (tone) {
        SpinnerTone.ACCENT -> R.layout.widget_spinner_accent
        SpinnerTone.SEC -> R.layout.widget_spinner_sec
    }
    AndroidRemoteViews(
        remoteViews = RemoteViews(ctx.packageName, layout),
        modifier = GlanceModifier.size(size),
    )
}
