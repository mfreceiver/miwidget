package com.mar.miwidget.work

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.mar.miwidget.debuglog.DebugLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException

object RerenderScheduler {
    internal const val ACTION = "com.mar.miwidget.action.RENDER"
    private const val REQUEST_CODE = 0x5252

    fun schedule(context: Context, atEpochMs: Long) = setAlarm(context, pending(context), atEpochMs, wakeForFetch = false)
    fun cancel(context: Context) = cancelAlarm(context, pending(context))

    internal fun cancelLegacy(context: Context) {
        cancelAlarm(context, alarmIntent(context, REQUEST_CODE, null))
        cancelAlarm(context, alarmIntent(context, 0x5450, null))
    }

    private fun pending(context: Context) = alarmIntent(context, REQUEST_CODE, ACTION)
}

class RerenderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        val action = intent.action
        finishAfter {
            if (action == TimepointScheduler.ACTION) Experience.reconcile(app, fetch = true)
            else Experience.render(app)
        }
    }
}

/** Broadcasts cover durable claim and enqueue only. HTTP runs in the application's scope. */
internal fun BroadcastReceiver.finishAfter(block: suspend () -> Unit) {
    val pending = goAsync()
    CoroutineScope(Dispatchers.IO).launch {
        try {
            withTimeoutOrNull(8_000) { block() }
        } catch (_: IOException) {
            DebugLog.log("Experience", "alarm reconciliation storage unavailable")
        } finally {
            pending.finish()
        }
    }
}
