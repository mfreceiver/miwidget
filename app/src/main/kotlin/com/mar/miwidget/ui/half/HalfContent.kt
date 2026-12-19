package com.mar.miwidget.ui.half

import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.glance.GlanceModifier
import androidx.glance.LocalContext
import androidx.glance.action.clickable
import androidx.glance.appwidget.cornerRadius
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxHeight
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.semantics.contentDescription
import androidx.glance.semantics.semantics
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import com.mar.miwidget.config.QuotaDisplaySettings.WIDGET_2X1_MAX_LINES
import com.mar.miwidget.data.QuotaPanel
import com.mar.miwidget.data.WidgetProjection
import com.mar.miwidget.ui.Palette
import com.mar.miwidget.ui.Spinner
import com.mar.miwidget.ui.SpinnerTone
import com.mar.miwidget.ui.fs
import com.mar.miwidget.ui.strip.DetailButton
import com.mar.miwidget.ui.strip.QuotaLine
import com.mar.miwidget.ui.strip.QuotaLineDecoration
import com.mar.miwidget.ui.strip.QuotaStatusText
import com.mar.miwidget.ui.strip.StatusLine
import com.mar.miwidget.ui.strip.StripText
import com.mar.miwidget.ui.strip.WidgetQuotaLine
import com.mar.miwidget.ui.strip.WidgetQuotaText
import com.mar.miwidget.ui.strip.quotaAction
import com.mar.miwidget.ui.strip.quotaPanelEdge
import java.time.ZoneId

internal data class HalfQuotaText(val lines: List<WidgetQuotaLine>, val status: QuotaStatusText?)

internal fun halfQuotaText(panel: QuotaPanel, now: Long, zone: ZoneId) = HalfQuotaText(
    WidgetQuotaText.quotaLines(panel, WIDGET_2X1_MAX_LINES, now, zone),
    StripText.quotaPanelStatus(panel, now),
)

@Composable
internal fun HalfContent(projection: WidgetProjection, size: DpSize, now: Long, zone: ZoneId) {
    val panel = projection.quota
    val quota = halfQuotaText(panel, now, zone)
    val layout = HalfLayout(size, hasStatus = quota.status != null)
    val resources = LocalContext.current.resources
    val innerRadius = resources.getDimension(android.R.dimen.system_app_widget_inner_radius) /
        resources.displayMetrics.density
    Box(
        GlanceModifier.fillMaxSize().background(Palette.bg)
            .cornerRadius(android.R.dimen.system_app_widget_background_radius)
            .padding(horizontal = layout.rootPadH.dp, vertical = layout.rootPadV.dp),
    ) {
        Row(GlanceModifier.fillMaxSize()) {
            Box(GlanceModifier.width(layout.railWidth.dp).fillMaxHeight().padding(vertical = layout.railInsetV.dp)) {
                DetailButton(
                    detail = StripText.busOpenOnly(projection.bus.busy, projection.bus.key),
                    modifier = GlanceModifier.fillMaxSize().background(Palette.btnBgOn)
                        .cornerRadius(innerRadius.coerceAtMost(layout.railWidth / 2).dp),
                    iconModifier = GlanceModifier.size(16.dp),
                    spinnerSize = 13.dp,
                    tint = Palette.btnTextOn,
                )
            }
            Spacer(GlanceModifier.width(layout.gap.dp))
            Box(
                GlanceModifier.defaultWeight().fillMaxHeight()
                    .background(quotaPanelEdge(panel)).cornerRadius(innerRadius.dp).padding(1.dp),
            ) {
                Column(
                    GlanceModifier.fillMaxSize().background(Palette.panel)
                        .cornerRadius((innerRadius - 1f).coerceAtLeast(0f).dp)
                        .padding(horizontal = layout.panelPadH.dp, vertical = layout.panelPadV.dp)
                        .clickable(quotaAction(panel.status)),
                ) {
                    if (quota.lines.isEmpty()) {
                        val empty = StripText.quotaEmpty(panel)
                        Column(
                            GlanceModifier.fillMaxWidth().defaultWeight()
                                .semantics { contentDescription = empty.description },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            empty.title?.let {
                                Text(it, style = TextStyle(color = Palette.textPri, fontSize = fs(10f)), maxLines = 1)
                            }
                            empty.hint?.let { StatusLine(it, font = layout.statusFont) }
                        }
                    } else {
                        quota.lines.forEach { line ->
                            QuotaLine(
                                line, GlanceModifier.fillMaxWidth().defaultWeight(),
                                barWidth = layout.panelWidth, decoration = QuotaLineDecoration(layout.barSize),
                                nameFont = layout.nameFont, valueFont = layout.valueFont,
                            )
                        }
                    }
                    quota.status?.let { status ->
                        Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            if (panel.busy) {
                                Spinner(9.dp, SpinnerTone.SEC)
                                Spacer(GlanceModifier.width(4.dp))
                            }
                            StatusLine(status.text, status.tone, layout.statusFont)
                        }
                    }
                }
            }
        }
    }
}
