package com.mar.miwidget.ui

import androidx.compose.ui.graphics.Color
import androidx.glance.unit.ColorProvider
import com.mar.miwidget.data.Signal
import androidx.glance.color.ColorProvider as DayNight

// FIXME(glance-api): `androidx.glance.color.ColorProvider(day, night)` 与类型 `androidx.glance.unit.ColorProvider`
// 同名，这里用 import 别名区分；若 1.1.x 中工厂函数签名有出入，只需改本文件。

/**
 * 调色板（§5.1）。全部 `ColorProvider(day, night)`，API 31+ 由桌面按系统深色模式原生切换，
 * 不在代码里读 uiMode（§9-9）。颜色不放进 CompositionLocal，直接引用本单例（§3）。
 */
object Palette {
    /** 根底板，95% 不透明。 */
    val bg: ColorProvider = DayNight(day = Color(0xF2FFFFFF), night = Color(0xF21C1C1E))

    /** 线路名、已用%、默认色候车。 */
    val textPri: ColorProvider = DayNight(day = Color(0xFF1C1C1E), night = Color(0xFFF2F2F7))

    /** 第三列、提示、页脚、灰显数据。 */
    val textSec: ColorProvider = DayNight(day = Color(0xFF6E6E73), night = Color(0xFF9A9AA0))

    /** 候车 <3 分钟、额度 ≥90%、错误。 */
    val red: ColorProvider = DayNight(day = Color(0xFFD93025), night = Color(0xFFFF6B60))

    /** 候车 >15 分钟。 */
    val blue: ColorProvider = DayNight(day = Color(0xFF1A73E8), night = Color(0xFF7AAEFF))

    /** 额度 ≥75% / 超速、页脚错误、部分线路失败。 */
    val amber: ColorProvider = DayNight(day = Color(0xFFB45309), night = Color(0xFFFFB74D))

    /** 未选中图标格底色（§6.3 Off / Blocked）。 */
    val btnBg: ColorProvider = DayNight(day = Color(0xFFEDEDF0), night = Color(0xFF2C2C2E))

    /** 当前模式图标格底色（§6.3 On / Weak / Busy）。 */
    val btnBgOn: ColorProvider = DayNight(day = Color(0xFFDCE8FD), night = Color(0xFF1F3557))

    /** 4×1 内容面板底色（比根底板略深/略亮一档，形成层次）。 */
    val panel: ColorProvider = DayNight(day = Color(0xFFF1F3F8), night = Color(0xFF262A34))

    /** 4×1 内容面板 1dp 描边（外层 Box 底色 + 1dp padding 模拟）。 */
    val panelEdge: ColorProvider = DayNight(day = Color(0xFFDDE1EA), night = Color(0xFF383D4A))

    /** 选中图标 tint / 加载转圈颜色（token 名沿用原"选中按钮文字"，§5.1 〔R2〕）。 */
    val btnTextOn: ColorProvider = DayNight(day = Color(0xFF1A73E8), night = Color(0xFF8AB4F8))
}

/**
 * 语义色调（§5.2/§5.3 的着色结果）。纯函数只产出 [Tone]，渲染时再映射成 [Palette] 颜色，
 * 让着色规则可在 JVM 单测里断言。
 */
enum class Tone {
    PRI, SEC, RED, BLUE, AMBER;

    /** 对应的 [Palette] 颜色。 */
    val color: ColorProvider
        get() = when (this) {
            PRI -> Palette.textPri
            SEC -> Palette.textSec
            RED -> Palette.red
            BLUE -> Palette.blue
            AMBER -> Palette.amber
        }

    /** 灰显（§4.2 Loading / Error 的 prev 正文灰显）：[on] 时一律 [SEC]。 */
    fun grey(on: Boolean): Tone = if (on) SEC else this
}

/** 共享投影的语义色；各面板可单独淡化自己的读数。 */
fun Signal.toTone(): Tone = when (this) {
    Signal.Normal -> Tone.PRI
    Signal.Urgent, Signal.Critical -> Tone.RED
    Signal.Distant -> Tone.BLUE
    Signal.Warning -> Tone.AMBER
    Signal.Muted -> Tone.SEC
}
