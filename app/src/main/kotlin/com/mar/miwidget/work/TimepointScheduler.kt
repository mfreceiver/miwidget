package com.mar.miwidget.work

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent

/** Compatibility name for the independent network wake-up alarm. */
object TimepointScheduler {
    internal const val ACTION = "com.mar.miwidget.action.FETCH_DUE"
    private const val REQUEST_CODE = 0x5450

    suspend fun scheduleNext(context: Context) = Experience.reconcile(context)

    fun schedule(context: Context, atEpochMs: Long) = setAlarm(context, pending(context), atEpochMs)
    fun cancel(context: Context) = cancelAlarm(context, pending(context))

    private fun pending(context: Context) = alarmIntent(context, REQUEST_CODE, ACTION)
}

internal fun alarmIntent(context: Context, requestCode: Int, action: String?) =
    PendingIntent.getBroadcast(
        context,
        requestCode,
        Intent(context, RerenderReceiver::class.java).setAction(action),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

/**
 * 随缘更新（2026-11-30 用户裁定）：只用非精确闹钟，不声明也不申请 `SCHEDULE_EXACT_ALARM`。
 * 联网用 RTC_WAKEUP + 允许空闲投递，重绘用 RTC；系统会批量、延后投递，但协调器按实际 now 对账，
 * 延迟投递也能认领、重复投递幂等，所以不依赖精确时刻。
 */
internal fun setAlarm(context: Context, intent: PendingIntent, at: Long, wakeForFetch: Boolean = true) {
    val manager = context.getSystemService(AlarmManager::class.java)
    if (wakeForFetch) manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, intent)
    else manager.set(AlarmManager.RTC, at, intent)
}

internal fun cancelAlarm(context: Context, intent: PendingIntent) =
    context.getSystemService(AlarmManager::class.java).cancel(intent)
