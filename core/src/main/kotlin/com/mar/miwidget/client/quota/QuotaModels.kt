package com.mar.miwidget.client.quota

import java.util.Locale

/** 一个额度读数的稳定身份：上游节点键 [+ 池键] + 窗口键（设计 §1.1）。 */
data class QuotaItemKey(val node: String, val pool: String?, val window: String) {
    /** 唯一持久化到设置里的身份；显示名不进身份。 */
    val id: String get() = encodeId(node, pool, window)

    companion object {
        /** 按段转义百分号与斜杠；先按斜杠拆段，再解码一次即可还原原键。 */
        fun encodeId(node: String, pool: String?, window: String): String =
            listOfNotNull(node, pool, window).joinToString("/") { segment ->
                segment.replace("%", "%25").replace("/", "%2F")
            }
    }
}

/** 单项读数状态。NO_DATA = 项存在但读数为空；缺席的项不会出现在快照里。 */
enum class QuotaItemStatus { OK, NO_DATA }

/**
 * 一个额度读数（设计 §1.2）：由上游响应遍历发现，名称在 app 层派生。
 *
 * @property key 身份（节点键 / 池键 / 窗口键）。
 * @property nodeDisplayName 节点 `display_name`；缺或空 → null。
 * @property poolDisplayName 池 `display_name`；非池读数或缺失 → null。
 * @property usedPercent `used_percent`（0–100）；非有限数值 → null。
 * @property windowStartedAt `window_started_at`（epoch ms）；无效/缺失 → null。
 * @property resetsAt `resets_at`（epoch ms）；无效/缺失 → null。
 * @property status 读数状态。
 * @property stale 节点 `stale: true` 透传。
 * @property observedAt 所属节点的 `observed_at`（epoch ms）；无效/缺失 → null。
 */
data class QuotaItem(
    val key: QuotaItemKey,
    val nodeDisplayName: String?,
    val poolDisplayName: String?,
    val usedPercent: Double?,
    val windowStartedAt: Long?,
    val resetsAt: Long?,
    val status: QuotaItemStatus,
    val stale: Boolean = false,
    val observedAt: Long? = null,
) {
    companion object {
        /**
         * 保留给 core 调用方的百分比格式化 API；整数不带小数；浮点至多两位小数（`2.875 → "2.88%"`、`2.90 → "2.9%"`）；null → null。
         * 固定 [Locale.ROOT]：不随设备语言变成 `12,5%` 或非西方数字，上屏与单测都稳定。
         */
        fun formatPercent(v: Double?): String? {
            if (v == null) return null
            return if (v == Math.floor(v) && !v.isInfinite()) {
                "${v.toLong()}%"
            } else {
                String.format(Locale.ROOT, "%.2f", v).trimEnd('0').trimEnd('.') + "%"
            }
        }
    }
}

/**
 * 一次额度查询的快照：[items] 顺序 = 上游遍历顺序（节点键在 JSON 中的出现顺序；
 * 节点内先 `windows` 再 `pools`，池内按键出现顺序）。
 *
 * @property observedEpochSeconds 上游数据时间：全部带可解析 `observed_at` 节点的最新值；全缺 → null。
 */
data class QuotaSnapshot(
    val items: List<QuotaItem>,
    val observedEpochSeconds: Long? = null,
)

class AuthExpiredException(message: String = "auth expired") : Exception(message)

class QuotaTimeoutException(message: String = "重试后仍未收到响应") : Exception(message)

open class QuotaException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** 非 2xx 且非 401/403 的 HTTP 状态码。 */
class QuotaHttpException(val code: Int) : QuotaException("HTTP $code")

/** 封套对象类型、schema 版本或 upstreams 结构不符合契约。 */
class QuotaSchemaException(
    val version: Int?,
    val invalidObject: Boolean = false,
    val invalidUpstreams: Boolean = false,
) : QuotaException(
    when {
        invalidObject -> "invalid object (expected relay_upstream_status)"
        invalidUpstreams -> "invalid or missing upstreams object"
        else -> "unsupported schema_version ${version ?: "missing"} (expected 2)"
    },
)

/** 响应正文不是预期的 JSON（或根不是 JSON 对象）。 */
class QuotaParseException(cause: Throwable) : QuotaException("response is not the expected JSON", cause)

/** 地址 / 凭证不合法（请求发出前即可判定，文案可直接给用户看）。 */
class QuotaConfigException(message: String) : QuotaException(message)
