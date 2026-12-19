package com.mar.miwidget.data

import android.content.Context
import com.mar.miwidget.config.QuotaDisplaySettings

/**
 * 额度显示解析器（从 [QuotaDisplaySettings] 拆至 `data` 层以消除 `config <-> data` 循环依赖）：
 * 基于持久化顺序 / 停用集 / 自定义名与当次快照生成 [QuotaDisplay]。
 */
object QuotaDisplayResolver {

    /** 合成顺序：用户顺序里仍存在的 id 在前，其余按发现顺序追加在末尾。 */
    fun composeOrder(order: List<String>, snapshotItems: List<QuotaItemRow>): List<String> =
        QuotaDisplaySettings.composeOrder(order, snapshotItems.map { it.key.id })

    /**
     * 由配置 + 快照全量项解析可显示项：名称经 [QuotaNaming]（冲突前缀基于全量项，不受启停影响），
     * 顺序经 [composeOrder]。
     */
    fun resolve(config: QuotaDisplaySettings.DisplayConfig, snapshotItems: List<QuotaItemRow>): QuotaDisplay {
        val byId = snapshotItems.associateBy { it.key.id }
        val collisions = QuotaNaming.collidingNodes(snapshotItems)
        val composed = composeOrder(config.order, snapshotItems)
        val items = composed.map { id ->
            val item = byId.getValue(id)
            val defaultBase = QuotaNaming.defaultName(item, collisions)
            val plainBase = QuotaNaming.defaultName(item, emptySet())
            val alias = config.aliases[id]
            QuotaItemSpec(
                id = id,
                defaultBase = defaultBase,
                window = item.key.window,
                enabled = id !in config.disabled,
                alias = alias,
                node = item.key.node,
                pool = item.key.pool,
                plainBase = plainBase,
            )
        }
        return QuotaDisplay(items)
    }

    internal suspend fun setOrder(
        context: Context,
        gesture: QuotaDisplaySettings.SortGesture,
        targetIndex: Int,
        snapshotItems: List<QuotaItemRow>,
    ): QuotaDisplaySettings.DisplayConfig = QuotaDisplaySettings.setOrder(
        context = context,
        gesture = gesture,
        targetIndex = targetIndex,
        presentIds = snapshotItems.map { it.key.id },
    )
}
