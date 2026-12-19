package com.mar.miwidget.client.quota

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import java.time.Instant
import java.time.OffsetDateTime

/**
 * 额度响应 → [QuotaSnapshot] 的纯函数（设计 §1.3）。「额度有哪几种」完全由这里遍历发现：
 * 节点 → `windows` 直接成员 + `pools.<pool>` 的直接成员，成员是「窗口形状」才成为一项。
 *
 * 容错边界：只有封套级错误（object、schema_version 或 upstreams 不符）才抛异常；
 * 单个节点 / 单个窗口畸形只影响它自己（跳过或 NO_DATA）；非对象节点、池集合和池值会记录诊断。
 */
object QuotaParser {

    /** schema 2 契约版本。 */
    const val SCHEMA_VERSION = 2
    private const val OBJECT_TYPE = "relay_upstream_status"
    private val integerPattern = Regex("-?(?:0|[1-9][0-9]*)")
    private val timestampPattern = Regex("""[0-9]{4}-[0-9]{2}-[0-9]{2}[Tt][0-9]{2}:[0-9]{2}:[0-9]{2}(?:\.[0-9]{1,9})?(?:[Zz]|[+-][0-9]{2}:[0-9]{2})""")

    /**
     * 解析 `upstreams` 树。[log] 接收诊断行（不含凭证；调用方负责脱敏后再落日志）。
     * @throws QuotaSchemaException 封套对象类型或版本不符合契约。
     */
    fun parse(root: JsonObject, log: (String) -> Unit = {}): QuotaSnapshot {
        val version = (root["schema_version"] as? JsonPrimitive)
            ?.takeIf { !it.isString && integerPattern.matches(it.content) }
            ?.content?.toIntOrNull()
        if (version != SCHEMA_VERSION) throw QuotaSchemaException(version)
        if (root.stringOrNull("object") != OBJECT_TYPE) throw QuotaSchemaException(null, invalidObject = true)
        val upstreams = root["upstreams"] as? JsonObject ?: throw QuotaSchemaException(null, invalidUpstreams = true)
        val items = mutableListOf<QuotaItem>()
        var observed: Long? = null
        var hasValidNode = false
        var hadMalformedStructure = false
        for ((nodeKey, nodeValue) in upstreams) {
            if (nodeValue !is JsonObject) {
                hadMalformedStructure = true
                log("node=$nodeKey not-an-object skipped")
                continue
            }
            var nodeMalformed = false
            val stale = (nodeValue["stale"] as? JsonPrimitive)?.takeIf { !it.isString }?.content == "true"
            val nodeDisplayName = nodeValue.stringOrNull("display_name")?.takeIf { it.isNotBlank() }
            val nodeObservedInstant = parseInstant(nodeValue["observed_at"])
            val nodeObservedAt = nodeObservedInstant?.toEpochMilliOrNull()
            nodeObservedInstant?.epochSecond?.let { seconds ->
                observed = maxOf(observed ?: seconds, seconds)
            }
            val windowsRaw = nodeValue["windows"]
            val windows = windowsRaw as? JsonObject
            if (windowsRaw != null && windowsRaw !is JsonNull && windows == null) {
                nodeMalformed = true
                hadMalformedStructure = true
            }
            if (windows != null) {
                for ((windowKey, windowValue) in windows) {
                    if (windowValue !is JsonObject) {
                        nodeMalformed = true
                        hadMalformedStructure = true
                        continue
                    }
                    val item = windowItem(
                        QuotaItemKey(nodeKey, null, windowKey),
                        windowValue,
                        nodeDisplayName,
                        null,
                        stale,
                        nodeObservedAt,
                    )
                    if (item != null) items += item
                }
            }
            val pools = nodeValue["pools"]
            val poolsObj = pools as? JsonObject
            if (pools != null && pools !is JsonNull && poolsObj == null) {
                nodeMalformed = true
                hadMalformedStructure = true
                log("node=$nodeKey pools-not-an-object skipped")
            }
            for ((poolKey, poolValue) in poolsObj ?: emptyMap()) {
                if (poolValue !is JsonObject) {
                    nodeMalformed = true
                    hadMalformedStructure = true
                    log("node=$nodeKey pool=$poolKey not-an-object skipped")
                    continue
                }
                val poolDisplayName = poolValue.stringOrNull("display_name")?.takeIf { it.isNotBlank() }
                for ((windowKey, windowValue) in poolValue) {
                    if (windowKey == "display_name") continue
                    if (windowValue !is JsonObject) {
                        nodeMalformed = true
                        hadMalformedStructure = true
                        continue
                    }
                    val item = windowItem(
                        QuotaItemKey(nodeKey, poolKey, windowKey),
                        windowValue,
                        nodeDisplayName,
                        poolDisplayName,
                        stale,
                        nodeObservedAt,
                    )
                    if (item != null) items += item
                }
            }
            if (!nodeMalformed) hasValidNode = true
        }
        if (upstreams.isNotEmpty() && items.isEmpty() && !hasValidNode && hadMalformedStructure) {
            throw QuotaSchemaException(null, invalidUpstreams = true)
        }
        return QuotaSnapshot(items = items, observedEpochSeconds = observed)
    }

    /**
     * 一个候选成员 → [QuotaItem]；不是窗口形状（对象且含 `used_percent` / `remaining_percent` 键）→ null。
     * 仅缺少 `used_percent` 键时从 `remaining_percent` 推导；无有效读数 → NO_DATA。
     */
    private fun windowItem(
        key: QuotaItemKey,
        value: JsonElement?,
        nodeDisplayName: String?,
        poolDisplayName: String?,
        stale: Boolean,
        observedAt: Long?,
    ): QuotaItem? {
        if (value !is JsonObject) return null
        val hasUsed = value.containsKey("used_percent")
        val hasRemaining = value.containsKey("remaining_percent")
        if (!hasUsed && !hasRemaining) return null
        val used = if (hasUsed) value.finiteDouble("used_percent")
            else value.finiteDouble("remaining_percent")?.let { 100.0 - it }
        val percent = used?.coerceIn(0.0, 100.0)
        return QuotaItem(
            key = key,
            nodeDisplayName = nodeDisplayName,
            poolDisplayName = poolDisplayName,
            usedPercent = percent,
            windowStartedAt = value["window_started_at"]?.let(::parseInstantMs),
            resetsAt = value["resets_at"]?.let(::parseInstantMs),
            status = if (percent != null) QuotaItemStatus.OK else QuotaItemStatus.NO_DATA,
            stale = stale,
            observedAt = observedAt,
        )
    }

    private fun JsonObject.stringOrNull(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun JsonObject.finiteDouble(key: String): Double? =
        (this[key] as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull?.takeIf { it.isFinite() }

    /** RFC3339 时间字段转毫秒；无效字段不影响窗口读数。 */
    internal fun parseInstantMs(value: JsonElement?): Long? =
        parseInstant(value)?.toEpochMilliOrNull()

    private fun Instant.toEpochMilliOrNull(): Long? =
        runCatching { toEpochMilli() }.getOrNull()

    private fun parseInstant(value: JsonElement?): Instant? {
        val text = (value as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
        if (!timestampPattern.matches(text)) return null
        return runCatching { OffsetDateTime.parse(text).toInstant() }.getOrNull()
    }
}
