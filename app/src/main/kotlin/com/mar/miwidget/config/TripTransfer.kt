package com.mar.miwidget.config

import java.util.Base64
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/**
 * 单条行程导入/导出串：JSON → UTF-8 → Base64（标准字母表，无换行）。一次一条，不支持批量。
 *
 * 信封（版本字段 [VERSION] 便于日后演进，解码时未知版本明确拒绝）：`{"v":1,"trip":TripConfig}`；
 * TripConfig 含线路 lineId/targetOrder/站点 id/坐标等完整可重建信息（chelaile 的 salt/key 不在其内）。
 *
 * 导入语义 = 新增：[prepareImport] 给导入行程换新 id、名称重复时加序号后缀，调用方 add 即可，
 * 绝不覆盖/替换现有行程。解码「全有或全无」：任何不合法 → [TripTransferException]，此时尚未写入任何数据。
 */
object TripTransfer {
    const val VERSION = 1

    @Serializable
    private data class Envelope(
        @SerialName("v") val v: Int,
        val trip: TripConfig,
    )

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    fun encode(trip: TripConfig): String {
        val text = json.encodeToString(Envelope.serializer(), Envelope(VERSION, trip))
        return Base64.getEncoder().encodeToString(text.toByteArray(Charsets.UTF_8))
    }

    /** 解码 + 严格校验；失败抛 [TripTransferException]（message 为面向用户的中文原因）。 */
    fun decode(raw: String): TripConfig {
        val cleaned = raw.trim()
        if (cleaned.isEmpty()) throw TripTransferException("内容为空")
        val text = runCatching {
            // MIME 解码器容忍粘贴带来的换行/空白
            String(Base64.getMimeDecoder().decode(cleaned), Charsets.UTF_8)
        }.getOrElse { throw TripTransferException("不是有效的 Base64 文本") }
        val root = runCatching { json.parseToJsonElement(text) as? JsonObject }.getOrNull()
            ?: throw TripTransferException("数据格式不正确（不是 miwidget 行程导出串）")
        if ("trips" in root) throw TripTransferException("不支持批量导入，请逐条导入单个行程")
        val env = runCatching { json.decodeFromJsonElement(Envelope.serializer(), root) }
            .getOrElse { throw TripTransferException("数据格式不正确（不是 miwidget 行程导出串）") }
        if (env.v != VERSION) throw TripTransferException("不支持的版本 v${env.v}（本应用支持 v$VERSION）")
        validate(env.trip)
        return env.trip
    }

    /** 导入 = 新增：换新 id（避免与现有冲突）+ 名称重复时加序号后缀「名称 (2)」。 */
    fun prepareImport(trip: TripConfig, existing: List<TripConfig>, nowMs: Long = System.currentTimeMillis()): TripConfig {
        val ids = existing.mapTo(HashSet()) { it.id }
        var n = nowMs
        while ("trip-$n" in ids) n++
        return trip.copy(id = "trip-$n", name = uniqueName(trip.name.trim(), existing.map { it.name }))
    }

    /**
     * 复制行程 = 新增：换新 id、名称按 [duplicateName] 加「(复制)」后缀、`revision = 0`（仓库保存时重新分配），
     * 时点 / 线路 / 页脚站名原样保留。
     */
    fun prepareDuplicate(source: TripConfig, existing: List<TripConfig>, nowMs: Long = System.currentTimeMillis()): TripConfig {
        val ids = existing.mapTo(HashSet()) { it.id }
        var n = nowMs
        while ("trip-$n" in ids) n++
        return source.copy(
            id = "trip-$n",
            name = duplicateName(source.name.trim(), existing.map { it.name }),
            revision = 0,
        )
    }

    fun uniqueName(name: String, existing: List<String>): String {
        if (name !in existing) return name
        var i = 2
        while ("$name ($i)" in existing) i++
        return "$name ($i)"
    }

    /** 复制行程的名称：`原名 (复制)`，仍重复则 `原名 (复制 2)`、`原名 (复制 3)`…。 */
    fun duplicateName(name: String, existing: List<String>): String {
        val base = "$name (复制)"
        if (base !in existing) return base
        var i = 2
        while ("$name (复制 $i)" in existing) i++
        return "$name (复制 $i)"
    }

    private fun validate(t: TripConfig) {
        if (t.name.isBlank()) throw TripTransferException("名称为空")
        val h = t.hour
        val m = t.minute
        if ((h == null) != (m == null)) throw TripTransferException("时点不合法")
        if (h != null && m != null && (h !in 0..23 || m !in 0..59)) throw TripTransferException("时点不合法")
        // 旧导出串里的 windowMin / autoFetch / autoSwitch 由 Json(ignoreUnknownKeys) 静默丢弃，不再校验
        if (t.lines.isEmpty()) throw TripTransferException("没有线路")
        t.lines.forEachIndexed { j, l ->
            if (l.lineId.isBlank() || l.stationId.isBlank()) {
                throw TripTransferException("线路 ${j + 1}：lineId / stationId 为空")
            }
        }
    }
}

class TripTransferException(message: String) : Exception(message)
