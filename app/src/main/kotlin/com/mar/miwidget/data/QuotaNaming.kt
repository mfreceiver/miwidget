package com.mar.miwidget.data

import com.mar.miwidget.config.QuotaDisplaySettings

/**
 * 额度项命名的唯一来源（额度自适应-架构设计 §3）。所有 UI（桌面 2×1/2×2、弹窗卡片、设置页）
 * 只经这里取文本，不得各自拼接。
 *
 * - 基名 = 自定义名 || 池 `display_name`（缺则池键）|| 节点 `display_name`（缺则节点键）；
 * - 同一默认基名出现在 ≥2 个不同节点上 → 这些节点的项前缀节点键（`ag-mfe Gemini` / `ag-mfr Gemini`）；
 *   前缀规则只对默认名生效，自定义名完全按用户输入、不参与去重；
 * - 展示名 = `"基名 窗口键"`，窗口键原样（`5h` / `1w` / `1mo` …）。
 */
object QuotaNaming {
    /** 自定义名上限（码点数）；超出部分在输入框就不可输入。 */
    const val MAX_LABEL_CHARS = QuotaDisplaySettings.MAX_LABEL_CHARS

    /** 规范化用户输入：去首尾空白、按码点截断到 [MAX_LABEL_CHARS]、空白 → null（恢复默认）。 */
    fun normalizeAlias(input: String): String? = QuotaDisplaySettings.normalizeAlias(input)

    /** 输入框的实时截断（不去空白、不判空）：按码点截到 [MAX_LABEL_CHARS]，不拆开代理对；超出部分不可输入。 */
    fun limit(input: String): String = QuotaDisplaySettings.limitAlias(input)

    /** 不含自定义名与冲突前缀的基名：池名 || 节点名（display_name 缺或空白回退键）。 */
    private fun defaultBase(item: QuotaItemRow): String {
        val pool = item.key.pool
        return if (pool != null) label(item.poolDisplayName, pool) else label(item.nodeDisplayName, item.key.node)
    }

    /** 需要"前缀节点键"的节点集合：同一默认基名出现在 ≥2 个不同节点上（应基于快照全量项计算）。 */
    fun collidingNodes(items: List<QuotaItemRow>): Set<String> = items
        .groupBy { defaultBase(it) }
        .values
        .flatMap { rows -> rows.map { it.key.node }.distinct().takeIf { it.size >= 2 }.orEmpty() }
        .toSet()

    /** 默认名含全量快照计算出的冲突前缀。 */
    fun defaultName(item: QuotaItemRow, collisionNodes: Set<String>): String {
        val base = defaultBase(item)
        return if (item.key.node in collisionNodes) "${item.key.node} $base" else base
    }

    /** 基名与窗口键拼接成展示名的唯一入口（`"GLM Coding 5h"` / `"ag-mfe Gemini 1w"`）；UI 不得各自拼接。 */
    fun windowLabel(base: String, window: String): String = "$base $window"

    private fun label(display: String?, key: String): String = display?.trim()?.takeIf { it.isNotEmpty() } ?: key
}
