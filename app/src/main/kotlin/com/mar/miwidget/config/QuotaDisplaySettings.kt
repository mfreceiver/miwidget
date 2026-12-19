package com.mar.miwidget.config

import android.content.Context
import androidx.datastore.core.DataMigration
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.mar.miwidget.client.StrictJson
import com.mar.miwidget.retry.retryWithBackoff
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.io.IOException

/**
 * 额度显示范围、排序与自定义名（额度自适应-架构设计 §5）。额度种类完全由上游响应发现，
 * 这里只持久化**项 id**（`节点/[/池]/窗口`），不认识任何枚举：
 *
 * - 弹窗：显示全部启用项（按合成顺序）；
 * - 2×1 widget 右栏：取启用项前 [WIDGET_2X1_MAX_LINES] (2) 个；
 * - 1×1 widget：无额度行。
 *
 * 存储：独立 DataStore，三个 JSON 字符串键（见 [KEY_ORDER] / [KEY_DISABLED] / [KEY_ALIASES]）。
 * 0.7.x 的枚举名 CSV 键与更早的 `show_*` 布尔键**不迁移**：首次读取时一次性删除（拍板 5）。
 */
object QuotaDisplaySettings {

    /** 2×1 右栏最多显示的额度行数。 */
    const val WIDGET_2X1_MAX_LINES = 2

    /**
     * @property order 用户排过的 id；只含曾出现过的项（消失项的 id 仍保留在原位，重新出现时沿用）。
     * @property disabled 停用的 id；新项默认不在其中 = 默认启用。
     * @property aliases id → 自定义名（已经 [QuotaNaming.normalizeAlias] 规范化）。
     */
    data class DisplayConfig(
        val order: List<String> = emptyList(),
        val disabled: Set<String> = emptySet(),
        val aliases: Map<String, String> = emptyMap(),
    )

    private val KEY_ORDER = stringPreferencesKey("quota_item_order")
    private val KEY_DISABLED = stringPreferencesKey("quota_item_disabled")
    private val KEY_ALIASES = stringPreferencesKey("quota_item_aliases")

    /** 0.7.x 及更早的键，仅用于一次性清理。 */
    private val LEGACY_KEYS = listOf(
        stringPreferencesKey("quota_order"),
        stringPreferencesKey("quota_disabled"),
        booleanPreferencesKey("show_GLM"),
        booleanPreferencesKey("show_GPT_MFR"),
        booleanPreferencesKey("show_CLAUDE"),
    )

    private val json = Json { ignoreUnknownKeys = true }

    private val Context.store by preferencesDataStore(
        name = "miwidget_quota_display",
        produceMigrations = { listOf(RemoveLegacyKeys) },
    )

    internal object RemoveLegacyKeys : DataMigration<Preferences> {
        override suspend fun shouldMigrate(currentData: Preferences): Boolean =
            LEGACY_KEYS.any { it in currentData.asMap() }

        override suspend fun migrate(currentData: Preferences): Preferences =
            currentData.toMutablePreferences().apply { LEGACY_KEYS.forEach { remove(it) } }

        override suspend fun cleanUp() = Unit
    }

    /** 自定义名上限（码点数）。 */
    const val MAX_LABEL_CHARS = 16

    /** 规范化用户输入：去首尾空白、按码点截断到 [MAX_LABEL_CHARS]、空白 → null。 */
    fun normalizeAlias(input: String): String? = limitAlias(input.trim()).takeIf { it.isNotEmpty() }

    /** 按码点截断（不拆代理对）。 */
    fun limitAlias(input: String): String =
        if (input.codePointCount(0, input.length) <= MAX_LABEL_CHARS) input
        else input.substring(0, input.offsetByCodePoints(0, MAX_LABEL_CHARS))

    /** 读取失败或 JSON 损坏返回 null，由 Experience 保留上次已发布的配置且不写回覆盖原存储。 */
    suspend fun readConfigOrNull(context: Context): DisplayConfig? = try {
        decodeConfig(context.store.data.first())
    } catch (_: IOException) {
        null
    } catch (_: ConfigFormatException) {
        null
    }

    /**
     * 配置可观察流（widget / 弹窗持续订阅）：DataStore 写入后即时发出新配置。
     *
     * - 失败语义：可重试错误（[IOException] 与 [ConfigFormatException]）按指数退避重订阅
     *   （1s 起、成功发射后重置、上限 30s），持续重试直到读到有效数据或流被取消，避免损坏 JSON
     *   在应用启动订阅中引发未捕获崩溃或静默覆写磁盘；其余异常原样上抛；**不重发缓存值**——
     *   collectAsState 自身保留最后成功值，重发反而会在先成功后失败时造成无退避的立即重订阅风暴。
     * - 退避计数为**每次 collect 私有**：外层 flow 块冷启动时在内部重建重试链，
     *   同一 Flow 对象被重复收集或并行收集时各自持有独立计数，互不继承、互不干扰。
     *   CancellationException 直接上抛。
     */
    fun configFlow(context: Context): Flow<DisplayConfig> = configFlow(context.store)

    internal fun configFlow(
        store: DataStore<Preferences>,
        pause: suspend (Long) -> Unit = { delay(it) },
    ): Flow<DisplayConfig> =
        store.data
            .map(::decodeConfig)
            .retryWithBackoff(pause) { it is IOException || it is ConfigFormatException }
            .distinctUntilChanged()

    internal fun DisplayConfig.withEnabled(id: String, enabled: Boolean): DisplayConfig =
        copy(disabled = if (enabled) disabled - id else disabled + id)

    internal fun DisplayConfig.withAlias(id: String, input: String): DisplayConfig {
        val alias = normalizeAlias(input)
        return copy(aliases = if (alias == null) aliases - id else aliases + (id to alias))
    }

    /** 写入事务使用最新配置，直接返回落盘后的值。 */
    internal suspend fun edit(
        context: Context,
        transform: (DisplayConfig) -> DisplayConfig,
    ): DisplayConfig = edit(context.store, transform)

    private suspend fun edit(
        store: DataStore<Preferences>,
        transform: (DisplayConfig) -> DisplayConfig,
    ): DisplayConfig = decodeConfig(store.edit { prefs ->
        val previous = decodeConfig(prefs)
        val next = transform(previous)
        if (next != previous) encodeInto(prefs, next)
    })

    internal data class SortGesture(val id: String, val startOrder: List<String>) {
        val startIndex: Int get() = startOrder.indexOf(id)

        fun preview(currentOrder: List<String>, targetIndex: Int): List<String>? {
            if (currentOrder != startOrder || startIndex < 0 || targetIndex !in currentOrder.indices) return null
            return currentOrder.toMutableList().apply {
                add(targetIndex, removeAt(startIndex))
            }
        }
    }

    /** 在事务内对照最新顺序；手势起手版本失效或未换位时保留原配置。 */
    internal suspend fun setOrder(
        context: Context,
        gesture: SortGesture,
        targetIndex: Int,
        presentIds: List<String>,
    ): DisplayConfig = setOrder(context.store, gesture, targetIndex, presentIds)

    internal suspend fun setOrder(
        store: DataStore<Preferences>,
        gesture: SortGesture,
        targetIndex: Int,
        presentIds: List<String>,
    ): DisplayConfig = edit(store) { config ->
        val present = composeOrder(config.order, presentIds)
        val reordered = gesture.preview(present, targetIndex)
        if (reordered == null || reordered == present) config
        else config.copy(order = mergeOrder(config.order, reordered, present.toSet()))
    }

    /**
     * 合成顺序：用户顺序里**仍存在**的 id 按用户顺序 → 其余存在的 id 按发现顺序追加在末尾。
     * 消失项不显示但 [DisplayConfig.order] 里的位置保留；新项默认启用（不在 disabled 里）。
     */
    fun composeOrder(order: List<String>, presentIds: List<String>): List<String> {
        val present = presentIds.toCollection(LinkedHashSet())
        val kept = order.filter { it in present }
        return kept + present.filter { it !in kept }
    }

    /**
     * 用户重排后写回的完整顺序（§5「消失项不显示但顺序保留」）：现存项按新顺序；
     * 不在快照里的旧 id 仍留在原来前一个现存项之后（前面没有任何现存项则留在最前），
     * 这样上游短暂缺席的项重新出现时不会掉到末尾。
     */
    private fun mergeOrder(previous: List<String>, visibleOrder: List<String>, present: Set<String>): List<String> {
        val leading = mutableListOf<String>()
        val trailing = LinkedHashMap<String, MutableList<String>>()
        var anchor: String? = null
        for (id in previous) {
            when {
                id in present -> anchor = id
                anchor == null -> leading += id
                else -> trailing.getOrPut(anchor) { mutableListOf() } += id
            }
        }
        return leading + visibleOrder.flatMap { listOf(it) + trailing[it].orEmpty() }
    }

    internal fun decodeConfig(prefs: Preferences): DisplayConfig = DisplayConfig(
        order = decodeArray(KEY_ORDER.name, prefs[KEY_ORDER]).distinct(),
        disabled = decodeArray(KEY_DISABLED.name, prefs[KEY_DISABLED]).toSet(),
        aliases = decodeObject(KEY_ALIASES.name, prefs[KEY_ALIASES]),
    )

    internal fun encodeInto(prefs: MutablePreferences, config: DisplayConfig) {
        prefs[KEY_ORDER] = encodeArray(config.order)
        prefs[KEY_DISABLED] = encodeArray(config.disabled)
        prefs[KEY_ALIASES] = encodeObject(config.aliases)
    }

    /**
     * 严格解析数组键（ADR-07 防覆盖保护）：缺失返回空；损坏 JSON 或顶层非数组抛 [ConfigFormatException]；
     * 合法数组内的非字符串成员忽略。
     */
    private fun decodeArray(keyName: String, raw: String?): List<String> {
        val text = raw ?: return emptyList()
        val element = parseJsonElement(keyName, text)
        val array = element as? JsonArray
            ?: throw ConfigFormatException("$keyName JSON is not an array")
        return array.mapNotNull(::stringOf)
    }

    /**
     * 严格解析对象键（ADR-07 防覆盖保护）：缺失返回空；损坏 JSON 或顶层非对象抛 [ConfigFormatException]；
     * 合法对象内值非字符串的成员忽略。
     */
    private fun decodeObject(keyName: String, raw: String?): Map<String, String> {
        val text = raw ?: return emptyMap()
        val element = parseJsonElement(keyName, text)
        val obj = element as? JsonObject
            ?: throw ConfigFormatException("$keyName JSON is not an object")
        return obj.mapNotNull { (k, v) -> stringOf(v)?.let(::normalizeAlias)?.let { k to it } }.toMap(LinkedHashMap())
    }

    private fun parseJsonElement(keyName: String, raw: String): JsonElement = try {
        StrictJson.validate(raw)
        json.parseToJsonElement(raw)
    } catch (e: SerializationException) {
        throw ConfigFormatException("$keyName JSON parse failed: ${e.message}", e)
    } catch (e: IllegalArgumentException) {
        throw ConfigFormatException("$keyName JSON parse failed: ${e.message}", e)
    }

    private fun encodeArray(values: Collection<String>): String = JsonArray(values.map(::JsonPrimitive)).toString()

    private fun encodeObject(values: Map<String, String>): String =
        JsonObject(values.mapValues { JsonPrimitive(it.value) }).toString()

    private fun stringOf(element: JsonElement?): String? =
        (element as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
}
