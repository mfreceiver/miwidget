package com.mar.miwidget.data

/**
 * 额度重置提示的调度。文案规则在 ui `Fmt.resetHint`（≥24h 为 `n天`，24h 内为绝对时刻，到点隐藏），
 * 这里只回答「安排重绘的下一时刻」，供 WakePlan 安排桌面重绘；24h 阈值 [DAY_MS] 两端共用。
 *
 * 文案在三类时刻变化：到点（隐藏）、跨过 24h 阈值（`n天` → 绝对时刻）、每个整天边界（`n天` → `n−1天`）。
 * 跨过本地午夜时 `MM-dd HH:mm` 会缩成 `HH:mm`，这属于纯视觉缩短（旧文案仍然准确），不单独安排重绘，
 * 随下一次别的重绘生效。
 * 调度不依赖时间刻度：stale / 旧值 / 未知窗口的项没有刻度，但只要有提示就要安排重绘，
 * 否则桌面会沿用上一帧文案直到其他事件触发重绘。
 */
object ResetHint {
    val DAY_MS: Long = 24 * 3600_000L

    /** 文案下一次变化的时刻（严格晚于 [now]）；已到重置时刻 → null（文案不再变化）。 */
    fun nextChangeAt(resetAt: Long, now: Long): Long? {
        val remaining = resetAt - now
        if (remaining <= 0) return null
        val days = remaining / DAY_MS
        // 「n天」在剩余跌破 n×24h 的那一毫秒变化；+1 保证严格晚于 now，避免同一时刻反复调度。
        return if (days >= 1) resetAt - days * DAY_MS + 1 else resetAt
    }
}
