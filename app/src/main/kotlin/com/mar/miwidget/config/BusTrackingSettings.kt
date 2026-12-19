package com.mar.miwidget.config

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.mar.miwidget.retry.retryWithBackoff
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.io.IOException

/**
 * 公交关注全局预设：提醒区间 `[minMinutes, maxMinutes]` 分钟（闭区间）与轮询间隔 [intervalMinutes] 分钟。
 *
 * 区间与间隔对**所有行程**生效，由弹窗顶栏的设置入口（`TrackingPrefsDialog`）编辑；关注会话本身
 * 只记录行程与开始时刻，运行中的区间/间隔随时可改（服务直接订阅本设置流）。
 * 存储：独立 Preferences DataStore `miwidget_bus_tracking`，三个 int 键；读取失败回落默认值。
 *
 * @property minMinutes 命中区间的下界（含）：预计到站分钟 **≥** 此值才提醒。
 * @property maxMinutes 命中区间的上界（含）：预计到站分钟 **≤** 此值才提醒。
 * @property intervalMinutes 两轮查询之间的固定间隔；下界锁定 [BusTrackingSettings.MIN_INTERVAL_MINUTES]。
 */
data class BusTrackingPrefs(
    val minMinutes: Int = BusTrackingSettings.DEFAULT_MIN_MINUTES,
    val maxMinutes: Int = BusTrackingSettings.DEFAULT_MAX_MINUTES,
    val intervalMinutes: Int = BusTrackingSettings.DEFAULT_INTERVAL_MINUTES,
)

/** 带持久化单调版本号的预设快照，用于消除服务读盘与变更流之间的乱序覆盖。 */
data class VersionedBusTrackingPrefs(
    val prefs: BusTrackingPrefs = BusTrackingPrefs(),
    val version: Long = 0L,
)

object BusTrackingSettings {

    const val DEFAULT_MIN_MINUTES = 3
    const val DEFAULT_MAX_MINUTES = 8
    const val DEFAULT_INTERVAL_MINUTES = 1

    /** 间隔下界：只能大不能小。 */
    const val MIN_INTERVAL_MINUTES = 1
    const val MAX_INTERVAL_MINUTES = 15

    /** 区间两端允许的最大分钟数。 */
    const val MAX_RANGE_MINUTES = 60

    private val Context.store by preferencesDataStore(name = "miwidget_bus_tracking")
    private val MinKey = intPreferencesKey("min_minutes")
    private val MaxKey = intPreferencesKey("max_minutes")
    private val IntervalKey = intPreferencesKey("interval_minutes")
    private val VersionKey = longPreferencesKey("prefs_version")

    /** 默认预设。 */
    val DEFAULTS = BusTrackingPrefs()

    /**
     * 校验预设是否可用于一轮关注；合法返回 `null`，否则返回首个不满足项的中文说明（供设置弹窗直接展示）。
     * 顺序：最小分钟 → 最大分钟 → 区间次序 → 间隔。
     */
    fun validate(prefs: BusTrackingPrefs): String? {
        if (prefs.minMinutes !in 1..MAX_RANGE_MINUTES) return "最小分钟需在 1–$MAX_RANGE_MINUTES 之间"
        if (prefs.maxMinutes !in 1..MAX_RANGE_MINUTES) return "最大分钟需在 1–$MAX_RANGE_MINUTES 之间"
        if (prefs.minMinutes > prefs.maxMinutes) return "最小分钟不能大于最大分钟"
        if (prefs.intervalMinutes !in MIN_INTERVAL_MINUTES..MAX_INTERVAL_MINUTES) {
            return "查询间隔需在 $MIN_INTERVAL_MINUTES–$MAX_INTERVAL_MINUTES 分钟之间"
        }
        return null
    }

    /**
     * 归一化：区间两端夹到 `1..[MAX_RANGE_MINUTES]`，上下界颠倒时对调（两端的值都保留）；
     * 间隔夹到 `[MIN_INTERVAL_MINUTES]..[MAX_INTERVAL_MINUTES]`——最小值锁定为 1，只能大不能小。
     * 落盘前与读盘后都过一遍，损坏或旧版本的值不会把关注引擎带进死循环。
     */
    fun normalize(prefs: BusTrackingPrefs): BusTrackingPrefs {
        val min = prefs.minMinutes.coerceIn(1, MAX_RANGE_MINUTES)
        val max = prefs.maxMinutes.coerceIn(1, MAX_RANGE_MINUTES)
        val interval = prefs.intervalMinutes.coerceIn(MIN_INTERVAL_MINUTES, MAX_INTERVAL_MINUTES)
        return BusTrackingPrefs(
            minMinutes = minOf(min, max),
            maxMinutes = maxOf(min, max),
            intervalMinutes = interval,
        )
    }

    /** 读取预设；DataStore 读失败（IOException）回落默认值。 */
    suspend fun read(context: Context): BusTrackingPrefs = readVersioned(context).prefs

    /** 读取带版本号的预设；DataStore 读失败（IOException）回落默认值与版本 0。 */
    suspend fun readVersioned(context: Context): VersionedBusTrackingPrefs =
        try { decodeVersioned(context.store.data.first()) } catch (_: IOException) { VersionedBusTrackingPrefs() }

    /** 写入预设（先归一化并递增持久化版本号）。 */
    suspend fun save(context: Context, prefs: BusTrackingPrefs) {
        val normalized = normalize(prefs)
        context.store.edit {
            it[MinKey] = normalized.minMinutes
            it[MaxKey] = normalized.maxMinutes
            it[IntervalKey] = normalized.intervalMinutes
            it[VersionKey] = (it[VersionKey] ?: 0L) + 1L
        }
    }

    /** 预设变更流；暂时读失败保持上次成功值并指数退避重订阅。 */
    fun flow(context: Context): Flow<BusTrackingPrefs> =
        flowVersioned(context).map { it.prefs }.distinctUntilChanged()

    /** 带版本号的预设变更流；暂时读失败保持上次成功值并指数退避重订阅，恢复后继续发射新变更。 */
    fun flowVersioned(context: Context): Flow<VersionedBusTrackingPrefs> =
        flowVersioned(context.store.data)

    internal fun flowVersioned(
        source: Flow<Preferences>,
        pause: suspend (Long) -> Unit = { delay(it) },
    ): Flow<VersionedBusTrackingPrefs> =
        source
            .map(::decodeVersioned)
            .retryWithBackoff(pause) { it is IOException }
            .distinctUntilChanged()

    private fun decodeVersioned(prefs: Preferences): VersionedBusTrackingPrefs = VersionedBusTrackingPrefs(
        prefs = normalize(
            BusTrackingPrefs(
                minMinutes = prefs[MinKey] ?: DEFAULT_MIN_MINUTES,
                maxMinutes = prefs[MaxKey] ?: DEFAULT_MAX_MINUTES,
                intervalMinutes = prefs[IntervalKey] ?: DEFAULT_INTERVAL_MINUTES,
            ),
        ),
        version = prefs[VersionKey] ?: 0L,
    )
}
