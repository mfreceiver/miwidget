package com.mar.miwidget.config

import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.mutablePreferencesOf
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.IOException

/** 全局关注预设：默认值、校验文案与归一化（落盘前 / 读盘后都会过一遍）。 */
class BusTrackingSettingsTest {

    @Test
    fun `默认预设为三到八分 每分钟一次 间隔下界锁定为一分钟`() {
        val defaults = BusTrackingPrefs()
        assertEquals(3, defaults.minMinutes)
        assertEquals(8, defaults.maxMinutes)
        assertEquals(1, defaults.intervalMinutes)
        assertEquals(defaults, BusTrackingSettings.DEFAULTS)
        assertEquals(3, BusTrackingSettings.DEFAULT_MIN_MINUTES)
        assertEquals(8, BusTrackingSettings.DEFAULT_MAX_MINUTES)
        assertEquals(1, BusTrackingSettings.DEFAULT_INTERVAL_MINUTES)
        assertEquals(1, BusTrackingSettings.MIN_INTERVAL_MINUTES)
        assertEquals(15, BusTrackingSettings.MAX_INTERVAL_MINUTES)
        assertEquals(60, BusTrackingSettings.MAX_RANGE_MINUTES)
        // 默认值自身合法
        assertNull(BusTrackingSettings.validate(defaults))
        assertEquals(defaults, BusTrackingSettings.normalize(defaults))
    }

    @Test
    fun `validate 按最小分钟 最大分钟 区间次序 间隔的顺序报出第一处非法`() {
        assertNull(BusTrackingSettings.validate(BusTrackingPrefs(3, 8, 1)))
        assertNull(BusTrackingSettings.validate(BusTrackingPrefs(1, 60, 15)))
        assertNull(BusTrackingSettings.validate(BusTrackingPrefs(5, 5, 2)))
        assertEquals("最小分钟需在 1–60 之间", BusTrackingSettings.validate(BusTrackingPrefs(0, 8, 1)))
        assertEquals("最小分钟需在 1–60 之间", BusTrackingSettings.validate(BusTrackingPrefs(61, 8, 1)))
        assertEquals("最大分钟需在 1–60 之间", BusTrackingSettings.validate(BusTrackingPrefs(3, 0, 1)))
        assertEquals("最大分钟需在 1–60 之间", BusTrackingSettings.validate(BusTrackingPrefs(3, 61, 1)))
        assertEquals("最小分钟不能大于最大分钟", BusTrackingSettings.validate(BusTrackingPrefs(9, 8, 1)))
        assertEquals("查询间隔需在 1–15 分钟之间", BusTrackingSettings.validate(BusTrackingPrefs(3, 8, 0)))
        assertEquals("查询间隔需在 1–15 分钟之间", BusTrackingSettings.validate(BusTrackingPrefs(3, 8, 16)))
        // 多处非法时只报顺序最靠前的一项
        assertEquals("最小分钟需在 1–60 之间", BusTrackingSettings.validate(BusTrackingPrefs(0, 0, 0)))
        assertEquals("最大分钟需在 1–60 之间", BusTrackingSettings.validate(BusTrackingPrefs(3, 0, 0)))
        assertEquals("最小分钟不能大于最大分钟", BusTrackingSettings.validate(BusTrackingPrefs(20, 5, 0)))
        // 归一化之后的值一定合法
        assertNull(BusTrackingSettings.validate(BusTrackingSettings.normalize(BusTrackingPrefs(0, 0, 0))))
    }

    @Test
    fun `normalize 夹紧区间 颠倒时对调两端 间隔只能大不能小`() {
        // 越界夹到边界
        assertEquals(BusTrackingPrefs(1, 60, 1), BusTrackingSettings.normalize(BusTrackingPrefs(0, 100, 0)))
        assertEquals(BusTrackingPrefs(1, 60, 15), BusTrackingSettings.normalize(BusTrackingPrefs(-5, 999, 999)))
        // 上下界颠倒：两端都保留，只对调
        assertEquals(BusTrackingPrefs(3, 8, 1), BusTrackingSettings.normalize(BusTrackingPrefs(8, 3, 1)))
        assertEquals(BusTrackingPrefs(2, 45, 3), BusTrackingSettings.normalize(BusTrackingPrefs(45, 2, 3)))
        // 间隔最小锁定 1：0 与负数都变成 1
        assertEquals(1, BusTrackingSettings.normalize(BusTrackingPrefs(3, 8, -3)).intervalMinutes)
        assertEquals(1, BusTrackingSettings.normalize(BusTrackingPrefs(3, 8, 0)).intervalMinutes)
        // 合法值原样保留
        assertEquals(BusTrackingPrefs(5, 5, 2), BusTrackingSettings.normalize(BusTrackingPrefs(5, 5, 2)))
    }

    @Test
    fun `flowVersioned 暂时读错不中止订阅 下次保存恢复发射最新预设与版本`() = runTest {
        val minKey = intPreferencesKey("min_minutes")
        val verKey = longPreferencesKey("prefs_version")
        var attempt = 0
        val pauses = ArrayList<Long>()
        val upstream = flow {
            attempt++
            when (attempt) {
                1 -> {
                    emit(mutablePreferencesOf(minKey to 3, verKey to 1L))
                    throw IOException("transient read error")
                }
                else -> emit(mutablePreferencesOf(minKey to 5, verKey to 2L))
            }
        }

        val collected = BusTrackingSettings.flowVersioned(upstream) { pauses += it }.take(2).toList()
        assertEquals(listOf(1_000L), pauses)
        assertEquals(listOf(VersionedBusTrackingPrefs(BusTrackingPrefs(3, 8, 1), 1L), VersionedBusTrackingPrefs(BusTrackingPrefs(5, 8, 1), 2L)), collected)
    }
}
