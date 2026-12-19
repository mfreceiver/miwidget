package com.mar.miwidget.data

import com.mar.miwidget.config.QuotaDisplaySettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 额度项命名（额度自适应-架构设计 §3、§9）。 */
class QuotaNamingTest {

    private fun item(node: String, pool: String? = null, window: String = "5h", nodeDisplay: String? = null, poolDisplay: String? = null) =
        QuotaItemRow(QuotaItemKey(node, pool, window), nodeDisplayName = nodeDisplay, poolDisplayName = poolDisplay)

    @Test
    fun `有池用池 display_name 缺则池键`() {
        val gemini = item("ag-mfe", "gemini", poolDisplay = "Gemini")
        assertEquals("Gemini", QuotaNaming.defaultName(gemini, emptySet()))
        assertEquals("3p", QuotaNaming.defaultName(item("ag-mfe", "3p", "1w"), emptySet()))
        // 有池时节点名不参与：池没有 display_name 就回落到池键，而不是节点名
        assertEquals("gemini", QuotaNaming.defaultName(item("ag-mfe", "gemini", nodeDisplay = "AntiGravity"), emptySet()))
    }

    @Test
    fun `无池用节点 display_name 缺则节点键`() {
        assertEquals("GLM Coding", QuotaNaming.defaultName(item("glm", nodeDisplay = "GLM Coding"), emptySet()))
        assertEquals("codex-1", QuotaNaming.defaultName(item("codex-1", window = "1w"), emptySet()))
    }

    @Test
    fun `桌面名称只经 windowLabel 拼接 窗口键原样`() {
        assertEquals("ag-mfe Gemini 1w", QuotaNaming.windowLabel("ag-mfe Gemini", "1w"))
        assertEquals("codex-1 1w", QuotaItemSpec("codex-1/1w", "codex-1", "1w").name)
        assertEquals("kimi 1mo", QuotaItemSpec("kimi/1mo", "kimi", "1mo").name)
    }

    @Test
    fun `空白 display_name 回退键`() {
        assertEquals("glm", QuotaNaming.defaultName(item("glm", nodeDisplay = "   "), emptySet()))
        assertEquals("gemini", QuotaNaming.defaultName(item("ag-mfe", "gemini", poolDisplay = ""), emptySet()))
        assertEquals("GLM", QuotaNaming.defaultName(item("glm", nodeDisplay = " GLM "), emptySet()))
    }

    @Test
    fun `不同节点得到相同名称时前缀节点键 同节点不前缀`() {
        val a = item("ag-mfe", "gemini", poolDisplay = "Gemini")
        val b = item("ag-mfr", "gemini", poolDisplay = "Gemini")
        val a2 = item("ag-mfe", "gemini", "1w", poolDisplay = "Gemini")
        val glm = item("glm", nodeDisplay = "GLM")
        val collisions = QuotaNaming.collidingNodes(listOf(a, b, a2, glm))
        assertEquals(setOf("ag-mfe", "ag-mfr"), collisions)
        assertEquals("ag-mfe Gemini", QuotaNaming.defaultName(a, collisions))
        assertEquals("ag-mfr Gemini", QuotaNaming.defaultName(b, collisions))
        assertEquals("ag-mfe Gemini", QuotaNaming.defaultName(a2, collisions))
        assertEquals("GLM", QuotaNaming.defaultName(glm, collisions))

        // 同一节点两个池同名：不前缀（只有一个节点）
        val p1 = item("n", "p1", poolDisplay = "X")
        val p2 = item("n", "p2", poolDisplay = "X")
        assertEquals(emptySet<String>(), QuotaNaming.collidingNodes(listOf(p1, p2)))
    }

    @Test
    fun `自定义名优先 且不参与去重`() {
        val a = item("ag-mfe", "gemini", poolDisplay = "Gemini")
        val b = item("ag-mfr", "gemini", poolDisplay = "Gemini")
        val items = listOf(a, b)
        fun resolve(aliases: Map<String, String>) =
            QuotaDisplayResolver.resolve(QuotaDisplaySettings.DisplayConfig(aliases = aliases), items).items
        val first = resolve(mapOf(a.key.id to "Gemini"))
        assertEquals(listOf("Gemini", "ag-mfr Gemini"), first.map { it.base })
        assertEquals(listOf("ag-mfe Gemini", "ag-mfr Gemini"), first.map { it.defaultBase })
        assertEquals(listOf("Same", "Same"), resolve(mapOf(a.key.id to "Same", b.key.id to "Same")).map { it.base })
    }

    @Test
    fun `normalizeAlias 去首尾空白 空白为 null 码点截断到 16`() {
        assertEquals("GLM", QuotaNaming.normalizeAlias("  GLM "))
        assertNull(QuotaNaming.normalizeAlias(""))
        assertNull(QuotaNaming.normalizeAlias("   "))
        assertEquals(QuotaNaming.MAX_LABEL_CHARS, 16)
        assertEquals("1234567890123456", QuotaNaming.normalizeAlias("1234567890123456789"))
        assertEquals("一二三四五六七八九十一二三四五六", QuotaNaming.normalizeAlias("一二三四五六七八九十一二三四五六七八九"))
        // 16 个码点：代理对不拆（😀 占 2 个 char，16 个仍是 16 码点）
        val emoji = "😀".repeat(16)
        assertEquals(emoji, QuotaNaming.normalizeAlias(emoji + "x"))
        assertEquals(32, QuotaNaming.normalizeAlias(emoji + "x")!!.length)
    }

    @Test
    fun `limit 实时截断不去空白 16 码点后不可输入`() {
        assertEquals(" a b ", QuotaNaming.limit(" a b "))
        assertEquals("1234567890123456", QuotaNaming.limit("1234567890123456789"))
        assertEquals("", QuotaNaming.limit(""))
        // 16 个 😀 之后再输入一个 😀：被截掉，且不留下半个代理对
        val emoji = "😀".repeat(17)
        assertEquals("😀".repeat(16), QuotaNaming.limit(emoji))
    }
}
