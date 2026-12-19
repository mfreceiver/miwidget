package com.mar.miwidget.data

// 接缝：设计稿 §13.2 的正本位置是 data/Freshness.kt，集成时迁移或委托，数值以 §12 走查结论为准。

/** 过期与新鲜度常量（§4.3、§6.5、§12）。 */
object Freshness {
    /** 加载过期：`now - loadingSince > 20s` 视作 TIMEOUT（§4.3）。 */
    const val LOADING_TTL_MS: Long = 20_000L

    /** 公交快照新鲜：同时段且 ≤60s（§6.5）。 */
    const val BUS_FRESH_MS: Long = 60_000L

    /** 额度快照新鲜：≤30min（§6.5、§8.5）。 */
    const val QUOTA_FRESH_MS: Long = 30L * 60_000L

    /** 额度弹窗刷新阈值：打开弹窗时快照 >5min 才重拉（v2 弹窗 §3）。 */
    const val QUOTA_DIALOG_MS: Long = 5L * 60_000L

    /** 额度快照从查询后第 40 分钟起转为旧值。 */
    const val QUOTA_AGE_NOTICE_MS: Long = 40L * 60_000L

    /** 公交弹窗数字淡化阈值：查询时刻距今 >5min 数字淡化（v2 弹窗 §3）。 */
    const val BUS_DIALOG_DIM_MS: Long = 5L * 60_000L

    internal fun quotaStaleAt(queriedAt: Long): Long = queriedAt + QUOTA_AGE_NOTICE_MS

    internal fun busPredictionExpiresAt(predictedAt: Long, queriedAt: Long): Long =
        minOf(predictedAt + 60_000L, queriedAt + BUS_DIALOG_DIM_MS) + 1L
}
