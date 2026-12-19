package com.mar.miwidget.ui

import org.junit.Assert.assertEquals
import org.junit.Test

/** 编辑页线路数字字段按下标为键：删中间一条后键必须前移，数据不错位。 */
class LineNumbersTest {
    @Test
    fun `删除中间线路 后面的键前移`() {
        val m = mapOf(0 to "a", 1 to "b", 2 to "c")
        assertEquals(mapOf(0 to "a", 1 to "c"), m.removeLineAt(1))
        assertEquals(mapOf(0 to "b", 1 to "c"), m.removeLineAt(0))
        assertEquals(mapOf(0 to "a", 1 to "b"), m.removeLineAt(2))
    }
}
