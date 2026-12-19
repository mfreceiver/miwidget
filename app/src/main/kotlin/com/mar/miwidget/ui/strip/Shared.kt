package com.mar.miwidget.ui.strip

import android.content.Context
import android.content.Intent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.glance.ColorFilter
import androidx.glance.GlanceModifier
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.action.ActionParameters
import androidx.glance.action.actionParametersOf
import androidx.glance.action.actionStartActivity
import androidx.glance.action.clickable
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.cornerRadius
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.ContentScale
import androidx.glance.layout.size
import androidx.glance.semantics.contentDescription
import androidx.glance.semantics.semantics
import androidx.glance.unit.ColorProvider
import com.mar.miwidget.BuildConfig
import com.mar.miwidget.R
import com.mar.miwidget.data.DetailContract
import com.mar.miwidget.data.ProjectionInput
import com.mar.miwidget.data.Projections
import com.mar.miwidget.data.Target
import com.mar.miwidget.data.WidgetProjection
import com.mar.miwidget.ui.Palette
import com.mar.miwidget.ui.Spinner
import com.mar.miwidget.work.Experience
import kotlinx.coroutines.flow.map
import java.time.ZoneId

private class RenderSample(val input: ProjectionInput) {
    val now = System.currentTimeMillis()
    val zone: ZoneId = ZoneId.systemDefault()
}

@Composable
internal fun ProjectedWidget(
    context: Context,
    content: @Composable (WidgetProjection, Long, ZoneId) -> Unit,
) {
    // 已排定的纯重绘也可重发相同输入，每次收到时重新取时钟。
    val inputs = remember(context) { Experience.inputs(context) }
    val samples = remember(inputs) { inputs.map(::RenderSample) }
    val sample by samples.collectAsState(remember(inputs) { RenderSample(inputs.value) })
    content(Projections.widget(sample.input, sample.now, sample.zone), sample.now, sample.zone)
}

internal fun detailAction(entry: WidgetDetail) = actionStartActivity(
    Intent().apply {
        setClassName(BuildConfig.APPLICATION_ID, DetailContract.ACTIVITY_CLASS)
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    },
    entry.parameters(),
)

internal fun settingsAction(page: String) = actionStartActivity(
    Intent().apply {
        setClassName(BuildConfig.APPLICATION_ID, DetailContract.MAIN_ACTIVITY_CLASS)
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    },
    actionParametersOf(ActionParameters.Key<String>(DetailContract.EXTRA_PAGE) to page),
)

@Composable
internal fun DetailButton(
    detail: WidgetDetail,
    modifier: GlanceModifier,
    iconModifier: GlanceModifier,
    spinnerSize: Dp,
    tint: ColorProvider,
    contentModifier: GlanceModifier? = null,
) {
    Box(
        modifier.semantics { contentDescription = detail.description }.clickable(detailAction(detail)),
        contentAlignment = Alignment.Center,
    ) {
        if (contentModifier != null) {
            Box(contentModifier, contentAlignment = Alignment.Center) {
                DetailIcon(detail, iconModifier, spinnerSize, tint)
            }
        } else {
            DetailIcon(detail, iconModifier, spinnerSize, tint)
        }
    }
}

@Composable
private fun DetailIcon(detail: WidgetDetail, modifier: GlanceModifier, spinnerSize: Dp, tint: ColorProvider) {
    if (detail.busy) {
        Spinner(spinnerSize)
    } else {
        Image(
            provider = ImageProvider(if (detail.target == Target.BUS) R.drawable.ic_bus else R.drawable.ic_quota),
            contentDescription = null,
            contentScale = ContentScale.Fit,
            modifier = modifier,
            colorFilter = ColorFilter.tint(tint),
        )
    }
}

/** 灰显：on=true 时替换为次要色（错误/无数据/暗淡态共用）。 */
internal fun ColorProvider.grey(on: Boolean): ColorProvider =
    if (!on) this else Palette.textSec

/** 候车着色：取整后 m <3 红、>15 蓝、其余默认；0 分即「进站」也是红。 */
fun waitTone(minutes: Int): com.mar.miwidget.ui.Tone = when {
    minutes < 3 -> com.mar.miwidget.ui.Tone.RED
    minutes > 15 -> com.mar.miwidget.ui.Tone.BLUE
    else -> com.mar.miwidget.ui.Tone.PRI
}
