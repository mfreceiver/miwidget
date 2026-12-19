package com.mar.miwidget.data

import com.mar.miwidget.client.quota.QuotaItemKey as CoreQuotaItemKey
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.nullable
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

/** 旧版界面模式的持久化镜像，用于兼容升级和降级。 */
@Serializable
enum class Screen { EMPTY, BUS, QUOTA, OFF_HOURS }

/** 图标 / 拉取目标（§6.5、§13.3）。[label] 用作图标 contentDescription。 */
@Serializable
enum class Target(val label: String) {
    BUS("公交"),
    QUOTA("额度"),
}

/**
 * 整体拉取失败的种类（§4.1 `lastError.kind`）。
 * [short] 用于页脚「查询失败（超时）· HH:mm」，[phrase] 用于无 prev 时的居中错误画面（§7.9）。
 */
@Serializable
enum class ErrorKind(val short: String, val phrase: String) {
    TIMEOUT("超时", "查询超时"),
    AUTH("认证过期", "认证过期"),
    NET("网络异常", "网络不可用"),
    API_CODE("接口异常", "接口返回异常"),

    /** 额度接口未配置（v3 §7）：不发网络请求，引导到 App 配置界面填写 URL+token。 */
    UNCONFIGURED("未配置", "额度接口未配置"),

    /** 额度接口已填写但地址/凭证本身不合法（请求发出前即可判定）。 */
    CONFIG("配置有误", "额度接口配置有误"),
}

/** 最近一次整体拉取失败（§4.1）。[at] = 失败时刻（epoch ms）。 */
@Serializable
data class UiError(
    val target: Target,
    val kind: ErrorKind,
    val at: Long,
)

/**
 * 一个公交时段 = 用户配置的一条行程（[TripConfig] 的时点视图）。时段不再有时窗与自动化开关：
 * 时点只是纯文本标注 / 排序依据，快照的归属键由选定时时刻给出。
 * @property id 行程 id（与 TripConfig.id 一致）。
 * @property hour/minute 时点标注；均为 null = 未设时点（弹窗 chip 时间位显示 `-`）。
 */
@Serializable
data class Period(
    val id: String,
    val label: String,
    val hour: Int? = null,
    val minute: Int? = null,
) {
    /** 是否设置了时点标注。 */
    val timed: Boolean get() = hour != null && minute != null
}

/**
 * 一班车（表格一行，§3 BusBody）。可由 client 的 `Eta(travelTime, arrivalTime, displayTime)` 直接映射。
 *
 * @property line 线路短名（配置里的 displayName，如 `B8` / `183路`，§8.3）。
 * @property travelTimeSec `eta.travelTime`（秒）；候车分钟 = round(/60)（§5.2）。
 * @property arrivalTime `eta.arrivalTime`（epoch ms），第三列优先显示其 HH:mm（§1-4）；null 时回落 [displayTime]。
 * @property displayTime `eta.displayTime`（实为 recommTip 原文）。
 * @property stationShort 健身回来三站不同时的站点短名（§8.4），WIDE 档第三列前缀；其余时段为 null。
 * @property busId 车辆唯一标识（上游 `busId`，「按车关注」用它把行铃铛标记关联到车辆）；缺或旧版快照为 null。
 * @property stopsAway 距候车站站数（0 = 下一站到），行铃铛 tooltip 用；缺或旧版快照为 null。
 */
@Serializable
data class BusRow(
    val line: String,
    val travelTimeSec: Int,
    val arrivalTime: Long? = null,
    val displayTime: String? = null,
    val stationShort: String? = null,
    val lineIndex: Int? = null,
    val busId: String? = null,
    val stopsAway: Int? = null,
)

/**
 * 一条查询失败的线路（§7.2 末尾橙色「查询失败」）。
 *
 * @property line 线路短名。
 * @property kind 失败归类（与整体失败的 [ErrorKind] 同一套），弹窗逐线展示原因用。
 */
@Serializable
data class FailedLine(
    val line: String,
    val kind: ErrorKind,
)

/**
 * 最近一次成功的公交结果（§4.1 `bus`）。
 *
 * @property period 所属时段。
 * @property periodStart 该次时段的开始时刻（epoch ms）。用它而非 [period] 判断"属于当前时段"，
 *   避免把昨天同名时段的快照当成今天的（§6.5 isFresh）。
 * @property queriedAt 查询完成时刻（epoch ms），页脚「HH:mm 查询」与新鲜度依据。
 * @property station 页脚站名；健身回来三站不同时写 `3站`（§8.4）。
 * @property rows 全部班次（travelTime ≥ 0），按 travelTime 升序；UI 侧会再防御性排序一次。
 * @property noCarLines 无车的线路短名（§7.2 无车提示）。
 * @property failedLines 查询失败（code≠0）的线路与原因（§7.2；弹窗逐线展示 ErrorKind）。
 */
@Serializable
data class BusSnapshot(
    val period: Period,
    val periodStart: Long,
    val queriedAt: Long,
    val station: String,
    val rows: List<BusRow> = emptyList(),
    val noCarLines: List<String> = emptyList(),
    val failedLines: List<FailedLine> = emptyList(),
    val progress: LineProgress? = null,
)

/**
 * 一个额度读数的稳定身份：上游节点键 [+ 池键] + 窗口键，与 core 的 `QuotaItemKey` 同构。
 * [id] 是唯一持久化到设置里的东西；显示名不进身份。上游改节点键即视为新项（拍板 4）。
 */
@Serializable
data class QuotaItemKey(
    val node: String,
    val pool: String? = null,
    val window: String,
) {
    val id: String get() = CoreQuotaItemKey.encodeId(node, pool, window)
}

/** 保留的单项失败模型，供可报告窗口级错误的数据源及缓存使用。[phrase] 为该格显示的短语。响应里没有的项就是不存在，不再有「缺席显示旧值」。 */
@Serializable
enum class QuotaItemError(val phrase: String) {
    TIMEOUT("超时"),
    AUTH("认证过期"),
    FAILED("失败"),
}

/**
 * 额度一项（一个节点/池的一个周期窗口）。
 *
 * @property usedPct 已用 %（0–100，可带小数，展示时取整）；null = 项存在但读数为空。
 * @property windowStartedAt 窗口起点（epoch ms），上游缺或畸形为 null；刻度按 [WindowScale] 推断。
 * @property resetAt 窗口重置时刻（epoch ms）；重置提示规则见 `Fmt.resetHint`（弹窗与 2×2 共用），刻度见 [WindowScale]。
 * @property stale 上游节点标记 stale；整包过期或本项 stale 时视觉上与旧值同款（Muted）。
 * @property error 非 null 时该行只显示错误短语。
 * @property observedAt 所属节点的上游观测时刻（epoch ms，来自节点 `observed_at`）；缺或旧版快照为 null。
 */
@Serializable
data class QuotaItemRow(
    val key: QuotaItemKey,
    val nodeDisplayName: String? = null,
    val poolDisplayName: String? = null,
    val usedPct: Double? = null,
    val windowStartedAt: Long? = null,
    val resetAt: Long? = null,
    val stale: Boolean = false,
    val error: QuotaItemError? = null,
    val observedAt: Long? = null,
) {
    /** 可显示重置提示：有读数、无错误、有重置时刻。桌面 2×2、弹窗与重绘调度共用此条件；文案见 `Fmt.resetHint`。 */
    val hasResetHint: Boolean get() = usedPct != null && error == null && resetAt != null
}

/**
 * 最近一次额度结果（§4.1 `quota`）。[items] 只含上游本次提供的项（含读数为空的项），
 * 顺序 = 上游发现顺序；缺席项不保留。显示名不在这里，由 [com.mar.miwidget.data.QuotaNaming] 渲染时派生。
 *
 * @property observedAt 快照级上游数据时间（epoch ms，全部上游对象节点有效 `observed_at` 的最新值；≠ [queriedAt]）；上游未给出为 null。
 *   面板展示优先按当前可见项的 [QuotaItemRow.observedAt] 取最新值，仅旧版快照（[itemObservedKnown] 为 false）
 *   或 Ready 空快照（上游未返回任何可见项）时回落此字段。
 * @property changedIds 与上一次快照相比读数变化的项 id。
 * @property itemObservedKnown 是否已按新解析器写入项级 [QuotaItemRow.observedAt]；旧版持久化 JSON 缺失此键时默认为 false。
 */
@Serializable
data class QuotaSnapshot(
    val queriedAt: Long,
    /** 必填：0.7.x 的六行快照没有 `items`，整体解码失败后由 [UiStateCodec] 只丢 quota / quotaEntry 两个字段。 */
    val items: List<QuotaItemRow>,
    val observedAt: Long? = null,
    val changedIds: List<String> = emptyList(),
    val itemObservedKnown: Boolean = false,
) {
    /** 尚无任何项的空快照。 */
    constructor(queriedAt: Long) : this(queriedAt, emptyList())
}

/**
 * 手动选定的公交关注时段（§6.5 OFF_HOURS 改版）：用户在非查询时段点了某个乘车动作后，
 * 即使不在该时段时窗内也按此时段的参数拉取并展示（R2b：手动选择优先）。
 *
 * @property period 选定的时段。
 * @property start 该次时段的开始时刻（epoch ms，作为快照归属键，与 [BusSnapshot.periodStart] 对齐）。
 * @property chosenAt 用户点选时刻（epoch ms），用于判定之后的公交错误是否属于本次手动查询。
 */
@Serializable
data class BusFocus(
    val period: Period,
    val start: Long,
    val chosenAt: Long,
)

/**
 * 画面由 [Projections] 从已对账的状态和配置推导。
 *
 * @property screen 当前模式的持久化值。
 * @property loading 正在加载的目标；null = 不在加载。
 * @property loadingSince 置位 [loading] 的时刻（epoch ms），20s 过期自愈（§4.3）。
 * @property offHoursUntil 固定画面自动回落时刻（epoch ms，§7.7）。
 * @property busFocus 手动选定的公交时段（OFF_HOURS 4 动作）；null = 无手动覆盖。
 * @property lastAutoSwitch 已处理过「时段开始强制切公交」的时段起点（epoch ms，§6.5 R2b）。
 */
@Serializable
data class UiState(
    val screen: Screen = Screen.EMPTY,
    val loading: Target? = null,
    val loadingSince: Long? = null,
    val offHoursUntil: Long? = null,
    val busFocus: BusFocus? = null,
    val lastAutoSwitch: Long? = null,
    val bus: BusSnapshot? = null,
    val quota: QuotaSnapshot? = null,
    val lastError: UiError? = null,
    val endpointRevision: Long = 0,
    val quotaEntry: Entry<QuotaSnapshot>? = null,
    val busEntries: List<BusEntry> = emptyList(),
    val tripRevisions: Map<String, Long> = emptyMap(),
    val busMigrated: Boolean = false,
    val legacyBusFailure: UiError? = null,
)

/**
 * UiState ⇄ JSON（§4.1：PreferencesGlanceStateDefinition 里只存一个 JSON 串）。
 * 解析失败不整包回落初始状态：整包解码失败时按字段逐个补救（见 [rescueLegacy]），
 * 仅损坏字段回落各自默认值（顶层不是 JSON 对象才为初始状态），保证渲染永不因脏数据崩溃。
 * 0.7.x 的额度 JSON（`rows[].provider`）与新类型不符：只丢 `quota` / `quotaEntry` 两个字段，
 * 公交、行程、偏好全部保留（拍板 5：旧额度快照丢弃，不迁移）。
 */
object UiStateCodec {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
    }

    /** 序列化为 JSON 串。 */
    fun encode(state: UiState): String = json.encodeToString(UiState.serializer(), state)

    /** 反序列化；null / 非 JSON 对象 → `UiState()`；字段级脏数据走 [rescueLegacy] 按字段补救。 */
    fun decode(raw: String?): UiState {
        if (raw.isNullOrBlank()) return UiState()
        return runCatching { json.decodeFromString(UiState.serializer(), raw) }
            .getOrElse { rescueLegacy(raw) }
    }

    /**
     * 兼容补救：整包解码失败时按**字段逐个独立解码**，单个字段损坏只丢它自己，
     * 其余仍兼容的字段（quota / bus / screen / lastError 等）全部保留。
     * （旧实现按预设分组整组丢弃，仅 lastError 坏也会连 quota/bus 一起丢。）
     * 顶层不是 JSON 对象 → 空状态；单个字段（含 screen）取不到时只回落该字段的默认值
     * （screen → [Screen.EMPTY]），其余可解码字段全部保留——并非整包空状态。
     */
    private fun rescueLegacy(raw: String): UiState {
        val obj = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull()
            ?: return UiState()
        fun <T> fieldOf(name: String, serializer: kotlinx.serialization.KSerializer<T>): T? =
            obj[name]?.let { runCatching { json.decodeFromJsonElement(serializer, it) }.getOrNull() }
        fun longOrNullOf(name: String): Long? = fieldOf(name, Long.serializer().nullable)
        return UiState(
            screen = fieldOf("screen", Screen.serializer()) ?: Screen.EMPTY,
            loading = fieldOf("loading", Target.serializer()),
            loadingSince = longOrNullOf("loadingSince"),
            offHoursUntil = longOrNullOf("offHoursUntil"),
            lastAutoSwitch = longOrNullOf("lastAutoSwitch"),
            busFocus = fieldOf("busFocus", BusFocus.serializer()),
            bus = fieldOf("bus", BusSnapshot.serializer()),
            quota = fieldOf("quota", QuotaSnapshot.serializer()),
            lastError = fieldOf("lastError", UiError.serializer()),
            endpointRevision = longOrNullOf("endpointRevision") ?: 0,
            quotaEntry = fieldOf("quotaEntry", Entry.serializer(QuotaSnapshot.serializer())),
            busEntries = fieldOf("busEntries", ListSerializer(BusEntry.serializer())).orEmpty(),
            tripRevisions = fieldOf("tripRevisions", MapSerializer(String.serializer(), Long.serializer())).orEmpty(),
            busMigrated = fieldOf("busMigrated", Boolean.serializer()) ?: false,
            legacyBusFailure = fieldOf("legacyBusFailure", UiError.serializer()),
        )
    }
}
