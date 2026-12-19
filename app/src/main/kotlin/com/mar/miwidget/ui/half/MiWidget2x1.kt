package com.mar.miwidget.ui.half

import android.content.Context
import androidx.glance.GlanceId
import androidx.glance.GlanceTheme
import androidx.glance.LocalSize
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.provideContent
import com.mar.miwidget.ui.strip.ProjectedWidget

class MiWidget2x1 : GlanceAppWidget() {
    override val stateDefinition = null
    override val sizeMode = HalfDims.sizeMode

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        provideContent {
            GlanceTheme {
                ProjectedWidget(context) { projection, now, zone ->
                    HalfContent(projection, LocalSize.current, now, zone)
                }
            }
        }
    }
}

class MiWidget2x1Receiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = MiWidget2x1()
}
