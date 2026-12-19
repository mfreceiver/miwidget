package com.mar.miwidget.ui.one

import android.content.Context
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.padding
import androidx.glance.layout.size
import com.mar.miwidget.ui.Palette
import com.mar.miwidget.ui.strip.DetailButton
import com.mar.miwidget.ui.strip.ProjectedWidget
import com.mar.miwidget.ui.strip.StripText

class MiWidget1x1 : GlanceAppWidget() {
    override val stateDefinition = null
    override val sizeMode = SizeMode.Responsive(setOf(DpSize(70.dp, 70.dp)))

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        provideContent {
            GlanceTheme {
                ProjectedWidget(context) { projection, _, _ ->
                    DetailButton(
                        detail = StripText.busOpenOnly(projection.bus.busy),
                        modifier = GlanceModifier.fillMaxSize().background(Palette.bg)
                            .cornerRadius(android.R.dimen.system_app_widget_background_radius).padding(6.dp),
                        contentModifier = GlanceModifier.fillMaxSize().background(Palette.btnBgOn).cornerRadius(14.dp),
                        iconModifier = GlanceModifier.size(28.dp),
                        spinnerSize = 28.dp,
                        tint = Palette.btnTextOn,
                    )
                }
            }
        }
    }
}

class MiWidget1x1Receiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = MiWidget1x1()
}
