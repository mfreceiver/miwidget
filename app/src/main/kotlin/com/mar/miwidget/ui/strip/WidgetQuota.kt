package com.mar.miwidget.ui.strip

import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import androidx.glance.GlanceModifier
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.layout.Alignment
import androidx.glance.layout.Column
import androidx.glance.layout.ContentScale
import androidx.glance.layout.Row
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.semantics.contentDescription
import androidx.glance.semantics.semantics
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import com.mar.miwidget.data.PanelStatus
import com.mar.miwidget.data.QuotaCell
import com.mar.miwidget.data.QuotaPanel
import com.mar.miwidget.data.Signal
import com.mar.miwidget.data.Target
import com.mar.miwidget.ui.Fmt
import com.mar.miwidget.ui.MainActivity
import com.mar.miwidget.ui.Palette
import com.mar.miwidget.ui.Tone
import com.mar.miwidget.ui.fs
import com.mar.miwidget.ui.toTone
import java.time.ZoneId

/**
 * 桌面额度行的纯数据：名称 / 读数 / 刻度 / 颜色 / 重置提示（2×1 右栏与原 2×2 额度面板共用，
 * 自 [com.mar.miwidget.ui.square] 迁出）。
 */
internal data class WidgetQuotaLine(
    val name: String,
    val value: String,
    val used: Float?,
    val elapsed: Float?,
    val tone: Tone,
    /** 完整重置元信息 `… 重置`（无障碍描述与宽面板默认）。 */
    val meta: String?,
    /** 不带「重置」后缀的提示；窄面板按宽度从 [meta] 逐级缩短时用。 */
    val resetHint: String? = null,
)

/** 单行装饰：进度条尺寸（高度不够时为 null）与重置提示文案。 */
internal data class QuotaLineDecoration(val barSize: QuotaBarSize?, val resetText: String? = null)

/** 桌面额度行文本：全部纯函数、无 Android 依赖，可 JVM 单测。 */
internal object WidgetQuotaText {

    /** 按 [capacity] 截取显示行；非 Ready 状态（读取中 / 未配置）不出行。 */
    fun quotaLines(panel: QuotaPanel, capacity: Int, now: Long, zone: ZoneId): List<WidgetQuotaLine> =
        if (panel.status == PanelStatus.Ready) panel.cells.take(capacity).map { quotaLine(it, now, zone) }
        else emptyList()

    /**
     * 名称 = 基名 + 窗口（来自 [QuotaCell.spec]，已由 QuotaNaming 解析）；无读数显示「未提供」，错误显示红色短语；
     * 颜色与刻度由 Projection 决定。
     */
    fun quotaLine(cell: QuotaCell, now: Long, zone: ZoneId): WidgetQuotaLine {
        val row = cell.row
        val error = row?.error
        val used = row?.usedPct?.takeIf { error == null }
        // 与弹窗共用 Fmt.resetHint：≥24h 为「n天」，24h 内为绝对时刻（跨天带日期），到点即隐藏；
        // 显示条件 hasResetHint 与重绘调度（Projection）同源。
        val hint = row?.takeIf { it.hasResetHint }?.resetAt?.let { Fmt.resetHint(it, now, zone) }
        return WidgetQuotaLine(
            name = cell.spec.name,
            value = error?.phrase ?: used?.let { "${Fmt.pct(it)}%" } ?: "未提供",
            used = used?.let { (it.coerceIn(0.0, 100.0) / 100.0).toFloat() },
            elapsed = cell.elapsedPercent?.let { it / 100f },
            tone = when {
                error != null -> Tone.RED
                used == null -> Tone.SEC
                cell.signal == Signal.Normal -> Tone.BLUE
                else -> cell.signal.toTone()
            },
            meta = hint?.let { "$it 重置" },
            resetHint = hint,
        )
    }
}

/** 额度面板描边：非刷新中的失败态（含认证失败）统一用琥珀色。 */
internal fun quotaPanelEdge(panel: QuotaPanel) =
    if (!panel.busy && panel.failure != null) Palette.amber else Palette.panelEdge

/** 额度面板点击：停用 / 未配置去设置页，其余开弹窗。 */
internal fun quotaAction(status: PanelStatus) = when (status) {
    PanelStatus.Disabled, PanelStatus.Unconfigured -> settingsAction(MainActivity.PAGE_QUOTA_SETTINGS)
    else -> detailAction(WidgetDetail(Target.QUOTA))
}

@Composable
internal fun QuotaLine(
    line: WidgetQuotaLine,
    modifier: GlanceModifier,
    barWidth: Float,
    decoration: QuotaLineDecoration,
    nameFont: Float,
    valueFont: Float,
) {
    val barSize = decoration.barSize
    val tone = line.tone
    val description = Fmt.safe(listOfNotNull(line.name, line.value, line.meta).joinToString(Fmt.SEP))
    Column(
        modifier.semantics { contentDescription = description },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                Fmt.safe(line.name),
                modifier = GlanceModifier.defaultWeight(),
                style = TextStyle(color = Palette.textSec, fontSize = fs(nameFont)),
                maxLines = 1,
            )
            Text(
                line.value,
                style = TextStyle(
                    color = tone.color, fontWeight = FontWeight.Bold,
                    fontSize = fs(if (line.used != null) valueFont else nameFont),
                ),
                maxLines = 1,
            )
        }
        if (barSize != null && barWidth > 0f) {
            val bitmap = QuotaBar.render(
                barWidth, line.used, line.elapsed, QuotaBar.toneColor(tone),
                heightDp = barSize.heightDp, barDp = barSize.barDp,
            )
            Image(
                provider = ImageProvider(bitmap),
                contentDescription = null,
                contentScale = ContentScale.FillBounds,
                modifier = GlanceModifier.fillMaxWidth().height(barSize.heightDp.dp),
            )
        }
        decoration.resetText?.let { StatusLine(it) }
    }
}

/** 次要信息行（重置提示 / 状态文字），默认 9sp 灰色。 */
@Composable
internal fun StatusLine(text: String, tone: Tone = Tone.SEC, font: Float = 9f, maxLines: Int = 1) {
    Text(
        Fmt.safe(text),
        style = TextStyle(color = tone.color, fontSize = fs(font)),
        maxLines = maxLines,
    )
}
