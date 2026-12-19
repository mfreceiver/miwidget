package com.mar.miwidget.app

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import androidx.glance.appwidget.GlanceAppWidgetManager
import com.mar.miwidget.debuglog.DebugLog
import com.mar.miwidget.ui.half.MiWidget2x1
import com.mar.miwidget.ui.half.MiWidget2x1Receiver
import com.mar.miwidget.ui.one.MiWidget1x1
import com.mar.miwidget.ui.one.MiWidget1x1Receiver
import com.mar.miwidget.work.Experience
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch

/** 桌面小组件宿主机刷新调度入口（位于组合根包 `app`，消除 `ui <-> ui.one / ui.half` 循环）。 */
object Widgets {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Volatile
    private var renderer: RenderQueue? = null

    internal fun signal(context: Context) {
        val queue = renderer ?: synchronized(this) {
            renderer ?: RenderQueue(scope) { draw(context.applicationContext) }.also { renderer = it }
        }
        queue.signal()
    }

    private suspend fun draw(context: Context) {
        val providers = listOf(
            MiWidget1x1Receiver::class.java to MiWidget1x1(),
            MiWidget2x1Receiver::class.java to MiWidget2x1(),
        )
        val manager = GlanceAppWidgetManager(context)
        for ((receiverClass, widget) in providers) {
            val ids = AppWidgetManager.getInstance(context)
                .getAppWidgetIds(ComponentName(context, receiverClass))
            for (id in ids) {
                try {
                    val glanceId = manager.getGlanceIdBy(id)
                    widget.update(context, glanceId)
                } catch (e: IllegalArgumentException) {
                    // 已删除/失效的实例：Glance 内部映射不存在，跳过该 id 继续其余
                    DebugLog.log("Widgets", "skip stale widget id=$id (${widget.javaClass.simpleName}): ${e.message}", android.util.Log.WARN)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    DebugLog.log("Widgets", "update ${widget.javaClass.simpleName} id=$id failed: ${e.message}", android.util.Log.WARN)
                }
            }
        }
    }

    suspend fun onTripsChanged(context: Context) = Experience.reconcile(context)
}

/** One host update at a time. An update arriving during a draw guarantees one more draw. */
internal class RenderQueue(scope: CoroutineScope, draw: suspend () -> Unit) {
    private val updates = Channel<Unit>(Channel.CONFLATED)

    init {
        scope.launch {
            for (signal in updates) {
                try {
                    draw()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    DebugLog.log("Widgets", "host update failed: ${e.javaClass.simpleName}")
                }
            }
        }
    }

    fun signal() { updates.trySend(Unit) }
}
