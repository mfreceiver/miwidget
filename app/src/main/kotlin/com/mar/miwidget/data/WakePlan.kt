package com.mar.miwidget.data

import java.time.ZoneId

data class WakePlan(val nextRenderAt: Long? = null, val nextFetchAt: Long? = null)

fun interface WakePlanner {
    fun plan(input: ProjectionInput, now: Long, zone: ZoneId): WakePlan
}

/**
 * 唤醒计划。公交自动调度已停用（没有时窗闹钟 / 自动拉取），桌面也不再展示公交预测：
 * - [WakePlan.nextRenderAt]：桌面额度读数变灰 / 重置提示变化的时刻；
 * - [WakePlan.nextFetchAt]：额度的到期拉取。
 * 弹窗里的公交预测由 DetailActivity 自己的前台心跳刷新，不依赖闹钟。
 */
object WakePlanning : WakePlanner {
    override fun plan(input: ProjectionInput, now: Long, zone: ZoneId): WakePlan {
        val quota = Projections.widget(input, now, zone).quota
        val state = input.state
        val quotaDue = state?.takeIf { input.quotaConfigured == true }?.let { it.quotaEntry.quotaDueAt(now) }
        return WakePlan(quota.nextVisualChangeAt, quotaDue)
    }
}
