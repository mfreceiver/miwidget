@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.mar.miwidget.config

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.mutablePreferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import com.mar.miwidget.client.quota.QuotaParser
import com.mar.miwidget.data.QuotaDisplayResolver
import com.mar.miwidget.data.toUi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import com.mar.miwidget.data.QuotaItemKey
import com.mar.miwidget.data.QuotaItemRow
import com.mar.miwidget.data.QuotaItemSpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 额度显示范围 / 排序 / 自定义名：按项 id 的纯函数逻辑测试（额度自适应-架构设计 §5、§9）。 */
class QuotaDisplaySettingsTest {
    @get:Rule
    val files = TemporaryFolder()

    private fun TestScope.store() = PreferenceDataStoreFactory.create(scope = backgroundScope) {
        files.root.resolve("quota.preferences_pb")
    }


    private fun row(node: String, pool: String? = null, window: String = "5h") =
        QuotaItemRow(QuotaItemKey(node, pool, window))

    private val glm = row("glm")
    private val codex = row("codex-1", window = "1w")
    private val gemini = row("ag-mfe", "gemini")
    private val threeP = row("ag-mfe", "3p", "1w")

    private val KEY_ORDER = stringPreferencesKey("quota_item_order")
    private val KEY_DISABLED = stringPreferencesKey("quota_item_disabled")
    private val KEY_ALIASES = stringPreferencesKey("quota_item_aliases")

    @Test
    fun `节点窗口斜杠 池路径和字面转义各有独立显示身份`() {
        val upstream = Json.parseToJsonElement(
            """{"object":"relay_upstream_status","schema_version":2,"upstreams":{"n":{
              "windows":{"p/w":{"used_percent":10},"p%2Fw":{"used_percent":20}},
              "pools":{"p":{"w":{"used_percent":90}}}
            }}}""",
        ).jsonObject
        val core = QuotaParser.parse(upstream)
        val rows = core.toUi(0).items
        val ids = listOf("n/p%2Fw", "n/p%252Fw", "n/p/w")
        assertEquals(ids, core.items.map { it.key.id })
        assertEquals(ids, rows.map { it.key.id })
        val config = QuotaDisplaySettings.DisplayConfig(disabled = setOf(ids.first()))
        val display = QuotaDisplayResolver.resolve(config, rows)
        assertEquals(ids, display.items.map { it.id })
        assertEquals(ids.drop(1), display.visible.map { it.id })
    }

    // ---- 存储编解码 ----------------------------------------------------------

    @Test
    fun `新键写入并读回 顺序 停用 自定义名`() {
        val prefs = mutablePreferencesOf()
        val cfg = QuotaDisplaySettings.DisplayConfig(
            order = listOf("codex-1/1w", "glm/5h", "ag-mfe/gemini/5h", "ag-mfe/3p/1w"),
            disabled = setOf("glm/5h"),
            aliases = mapOf("ag-mfe/gemini/5h" to "Gemini Pro"),
        )
        QuotaDisplaySettings.encodeInto(prefs, cfg)
        assertEquals("""["codex-1/1w","glm/5h","ag-mfe/gemini/5h","ag-mfe/3p/1w"]""", prefs[KEY_ORDER])
        assertEquals("""["glm/5h"]""", prefs[KEY_DISABLED])
        assertEquals("""{"ag-mfe/gemini/5h":"Gemini Pro"}""", prefs[KEY_ALIASES])
        assertEquals(cfg, QuotaDisplaySettings.decodeConfig(prefs))
    }

    @Test
    fun `键缺失为空配置 畸形与非字符串成员忽略 order 去重`() {
        assertEquals(QuotaDisplaySettings.DisplayConfig(), QuotaDisplaySettings.decodeConfig(mutablePreferencesOf()))

        val prefs = mutablePreferencesOf(
            KEY_ORDER to """["glm/5h","glm/5h",7,null,"codex-1/1w"]""",
            KEY_DISABLED to """["glm/5h",42]""",
            KEY_ALIASES to """{"glm/5h":"GLM","codex-1/1w":3}""",
        )
        val cfg = QuotaDisplaySettings.decodeConfig(prefs)
        assertEquals(listOf("glm/5h", "codex-1/1w"), cfg.order)
        assertEquals(setOf("glm/5h"), cfg.disabled)
        assertEquals(mapOf("glm/5h" to "GLM"), cfg.aliases)
    }

    @Test
    fun `损坏 JSON 或非预期顶层容器抛 ConfigFormatException 且 edit 拒绝覆盖原值`() = runTest {
        for ((key, badValue) in listOf(
            Pair(KEY_ORDER, "not json"),
            Pair(KEY_DISABLED, "{corrupt"),
            Pair(KEY_ALIASES, "not json"),
            Pair(KEY_ORDER, """{"a":1}"""),
            Pair(KEY_DISABLED, """{"a":1}"""),
            Pair(KEY_ALIASES, """["a"]"""),
        )) {
            org.junit.Assert.assertThrows(ConfigFormatException::class.java) {
                QuotaDisplaySettings.decodeConfig(mutablePreferencesOf(key to badValue))
            }
        }

        val store = store()
        store.edit { it[KEY_ORDER] = "{corrupt" }
        var threw = false
        try {
            QuotaDisplaySettings.setOrder(
                store,
                QuotaDisplaySettings.SortGesture(glm.key.id, listOf(glm.key.id, codex.key.id)),
                1,
                listOf(glm.key.id, codex.key.id),
            )
        } catch (_: ConfigFormatException) {
            threw = true
        }
        assertTrue("expected ConfigFormatException from setOrder on corrupt JSON", threw)
        assertEquals("{corrupt", store.data.first()[KEY_ORDER])

        // 含未加引号裸字面量（非严格 RFC 8259 JSON）同样必须拒绝且不覆盖原值
        val brokenArray = """["${glm.key.id}",broken]"""
        org.junit.Assert.assertThrows(ConfigFormatException::class.java) {
            QuotaDisplaySettings.decodeConfig(mutablePreferencesOf(KEY_ORDER to brokenArray))
        }
        store.edit { it[KEY_ORDER] = brokenArray }
        var threwBroken = false
        try {
            QuotaDisplaySettings.setOrder(
                store,
                QuotaDisplaySettings.SortGesture(glm.key.id, listOf(glm.key.id, codex.key.id)),
                1,
                listOf(glm.key.id, codex.key.id),
            )
        } catch (_: ConfigFormatException) {
            threwBroken = true
        }
        assertTrue("expected ConfigFormatException from setOrder on unquoted literal JSON", threwBroken)
        assertEquals(brokenArray, store.data.first()[KEY_ORDER])
    }

    @Test
    fun `configFlow 遇到损坏 JSON 或非法顶层容器不崩溃且恢复后继续发射`() = runTest {
        val store = store()
        store.edit { it[KEY_ORDER] = "{}" }

        val emitted = mutableListOf<QuotaDisplaySettings.DisplayConfig>()
        val backoffDelays = mutableListOf<Long>()
        var flowFailure: Throwable? = null
        val job = launch(backgroundScope.coroutineContext) {
            try {
                QuotaDisplaySettings.configFlow(
                    store,
                    pause = { ms ->
                        backoffDelays += ms
                        delay(ms)
                    },
                ).collect { emitted += it }
            } catch (t: Throwable) {
                if (t !is CancellationException) flowFailure = t
            }
        }
        runCurrent()
        // 非法 JSON 持续重订阅但不抛异常崩溃、不发射默认值、不覆写磁盘
        assertNull("configFlow must not throw ConfigFormatException to collector", flowFailure)
        assertTrue(emitted.isEmpty())
        assertEquals(listOf(1_000L), backoffDelays)
        assertEquals("{}", store.data.first()[KEY_ORDER])

        // 磁盘内容被修复为合法 JSON 后，推进退避时间，同一订阅自动恢复并发射新配置
        store.edit { it[KEY_ORDER] = """["glm/5h"]""" }
        advanceTimeBy(1_000L)
        runCurrent()
        assertNull(flowFailure)
        assertEquals(listOf(QuotaDisplaySettings.DisplayConfig(order = listOf("glm/5h"))), emitted)
        job.cancel()
    }

    @Test
    fun `旧键被一次性删除 新键保留`() = runTest {
        val old = mutablePreferencesOf(
            stringPreferencesKey("quota_order") to "GEMINI_5H,GLM_5H",
            stringPreferencesKey("quota_disabled") to "CODEX_1W",
            booleanPreferencesKey("show_GLM") to true,
            booleanPreferencesKey("show_GPT_MFR") to false,
            booleanPreferencesKey("show_CLAUDE") to true,
            KEY_ORDER to """["glm/5h"]""",
            KEY_DISABLED to """["glm/5h"]""",
            KEY_ALIASES to """{"glm/5h":"GLM"}""",
        )
        val migration = QuotaDisplaySettings.RemoveLegacyKeys
        assertTrue(migration.shouldMigrate(old))
        val prefs = migration.migrate(old)

        assertFalse(migration.shouldMigrate(prefs))
        assertNull(prefs[stringPreferencesKey("quota_order")])
        assertNull(prefs[stringPreferencesKey("quota_disabled")])
        assertNull(prefs[booleanPreferencesKey("show_GLM")])
        assertNull(prefs[booleanPreferencesKey("show_GPT_MFR")])
        assertNull(prefs[booleanPreferencesKey("show_CLAUDE")])
        assertEquals("""["glm/5h"]""", prefs[KEY_ORDER])
        assertEquals(old[KEY_DISABLED], prefs[KEY_DISABLED])
        assertEquals(old[KEY_ALIASES], prefs[KEY_ALIASES])
    }

    // ---- 合成顺序 -------------------------------------------------------------

    @Test
    fun `composeOrder 用户顺序里仍存在的在前 其余按发现顺序追加`() {
        val items = listOf(glm, codex, gemini, threeP)
        assertEquals(
            listOf(codex.key.id, threeP.key.id, glm.key.id, gemini.key.id),
            QuotaDisplayResolver.composeOrder(listOf(codex.key.id, threeP.key.id), items),
        )
        // 无用户顺序 = 全部按发现顺序
        assertEquals(items.map { it.key.id }, QuotaDisplayResolver.composeOrder(emptyList(), items))
        // 用户顺序里出现未知 id 直接忽略
        assertEquals(items.map { it.key.id }, QuotaDisplayResolver.composeOrder(listOf("ghost/5h"), items))
    }

    @Test
    fun `消失项不显示但其顺序位置保留 重新出现时沿用`() {
        val order = listOf(codex.key.id, gemini.key.id, glm.key.id, threeP.key.id)
        // gemini 消失
        val visible = listOf(codex, glm, threeP)
        assertEquals(listOf(codex.key.id, glm.key.id, threeP.key.id), QuotaDisplayResolver.composeOrder(order, visible))
        // 重新出现：回到原位（codex 之后）
        assertEquals(order, QuotaDisplayResolver.composeOrder(order, listOf(codex, glm, threeP, gemini)))
    }

    @Test
    fun `同一项连续拖动两次 基于上次落盘顺序并保留历史锚点`() = runTest {
        val store = store()
        val rows = listOf(glm, codex, threeP)
        val (a, b, c) = rows.map { it.key.id }
        val initial = QuotaDisplaySettings.DisplayConfig(listOf("leading", a, b, "missing", c))
        store.edit { QuotaDisplaySettings.encodeInto(it, initial) }
        val first = QuotaDisplaySettings.setOrder(store, QuotaDisplaySettings.SortGesture(a, listOf(a, b, c)), 2, rows.map { it.key.id })
        assertEquals(listOf("leading", b, "missing", c, a), first.order)
        val nextStart = QuotaDisplayResolver.composeOrder(first.order, rows)
        val second = QuotaDisplaySettings.setOrder(store, QuotaDisplaySettings.SortGesture(a, nextStart), 1, rows.map { it.key.id })
        assertEquals(listOf("leading", b, "missing", a, c), second.order)
        assertEquals(second, QuotaDisplaySettings.decodeConfig(store.data.first()))
    }

    @Test
    fun `首次拖动前新增或消失 从最新列表起手并保留旧项`() = runTest {
        val store = store()
        val a = glm.key.id
        val b = codex.key.id
        val c = gemini.key.id
        val initial = QuotaDisplaySettings.DisplayConfig(order = listOf(a, b), disabled = setOf(a), aliases = mapOf(a to "GLM"))
        store.edit { QuotaDisplaySettings.encodeInto(it, initial) }
        val rows = listOf(glm, gemini)
        val order = QuotaDisplayResolver.resolve(initial, rows).items.map { it.id }
        assertEquals(listOf(a, c), order)
        val result = QuotaDisplaySettings.setOrder(store, QuotaDisplaySettings.SortGesture(c, order), 0, rows.map { it.key.id })
        assertEquals(initial.copy(order = listOf(c, a, b)), result)
    }

    @Test
    fun `手势中成员或事务顺序变化时取消 不丢新项与历史锚点`() = runTest {
        val store = store()
        val a = glm.key.id
        val b = codex.key.id
        val initial = QuotaDisplaySettings.DisplayConfig(order = listOf(a, b, "missing"))
        store.edit { QuotaDisplaySettings.encodeInto(it, initial) }
        val start = QuotaDisplaySettings.SortGesture(a, listOf(a, b))
        for (rows in listOf(listOf(glm, codex, gemini), listOf(glm, gemini))) {
            assertEquals(initial, QuotaDisplaySettings.setOrder(store, start, 1, rows.map { it.key.id }))
        }
        val concurrent = initial.copy(order = listOf(b, "missing", a))
        store.edit { QuotaDisplaySettings.encodeInto(it, concurrent) }
        assertEquals(concurrent, QuotaDisplaySettings.setOrder(store, start, 1, listOf(glm.key.id, codex.key.id)))
        assertEquals(concurrent, QuotaDisplaySettings.decodeConfig(store.data.first()))
    }

    // ---- 解析可显示项 ----------------------------------------------------------

    @Test
    fun `resolve 新项默认启用 停用项仍在列表中但不可见`() {
        val display = QuotaDisplayResolver.resolve(
            QuotaDisplaySettings.DisplayConfig(order = listOf(codex.key.id), disabled = setOf(glm.key.id)),
            listOf(glm, codex, gemini),
        )
        assertEquals(
            listOf(
                QuotaItemSpec(codex.key.id, "codex-1", "1w", node = "codex-1", plainBase = "codex-1"),
                QuotaItemSpec(glm.key.id, "glm", "5h", enabled = false, node = "glm", plainBase = "glm"),
                QuotaItemSpec(gemini.key.id, "gemini", "5h", node = "ag-mfe", pool = "gemini", plainBase = "gemini"),
            ),
            display.items,
        )
        assertEquals(listOf(codex.key.id, gemini.key.id), display.visible.map { it.id })
        assertFalse(display.allDisabled)
    }

    @Test
    fun `resolve 全部停用 allDisabled 无项不是 allDisabled`() {
        val items = listOf(glm, codex)
        val all = QuotaDisplayResolver.resolve(QuotaDisplaySettings.DisplayConfig(disabled = items.map { it.key.id }.toSet()), items)
        assertTrue(all.allDisabled)
        assertEquals(emptyList<QuotaItemSpec>(), all.visible)

        assertFalse(QuotaDisplayResolver.resolve(QuotaDisplaySettings.DisplayConfig(), emptyList()).allDisabled)
    }

    @Test
    fun `resolve 自定义名优先 冲突前缀按全量项 不受启停影响`() {
        val a = QuotaItemRow(QuotaItemKey("ag-mfe", "gemini", "5h"), poolDisplayName = "Gemini")
        val b = QuotaItemRow(QuotaItemKey("ag-mfr", "gemini", "5h"), poolDisplayName = "Gemini")
        val c = QuotaItemRow(QuotaItemKey("glm", window = "5h"), nodeDisplayName = "GLM Coding")
        // b 被停用：a 的冲突前缀仍按全量项算
        val display = QuotaDisplayResolver.resolve(
            QuotaDisplaySettings.DisplayConfig(disabled = setOf(b.key.id), aliases = mapOf(c.key.id to "我的 GLM")),
            listOf(a, b, c),
        )
        assertEquals(
            QuotaItemSpec(a.key.id, "ag-mfe Gemini", "5h", node = "ag-mfe", pool = "gemini", plainBase = "Gemini"),
            display.items[0],
        )
        assertEquals(
            QuotaItemSpec(b.key.id, "ag-mfr Gemini", "5h", enabled = false, node = "ag-mfr", pool = "gemini", plainBase = "Gemini"),
            display.items[1],
        )
        assertEquals(
            QuotaItemSpec(c.key.id, "GLM Coding", "5h", alias = "我的 GLM", node = "glm", plainBase = "GLM Coding"),
            display.items[2],
        )
        // 设置页主行不带冲突前缀，来源由副标题表达；桌面/弹窗名称保持不变
        assertEquals(listOf("Gemini", "Gemini", "我的 GLM"), display.items.map { it.settingsBase })
        assertEquals(listOf("ag-mfe · gemini", "ag-mfr · gemini", "glm"), display.items.map { it.origin })
        assertEquals(listOf("ag-mfe Gemini 5h", "ag-mfr Gemini 5h", "我的 GLM 5h"), display.items.map { it.name })
        assertEquals(listOf(a.key.id, c.key.id), display.visible.map { it.id })
    }
}
