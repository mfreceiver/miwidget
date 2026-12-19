package com.mar.miwidget.config

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.mar.miwidget.debuglog.DebugLog
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicLong

/** 跨配置与协调器共享的配置互斥锁，放在 `config` 层消除 `config <-> work` 环依赖。 */
internal object ConfigLocks {
    val tripAndEndpoint = Mutex()
}

// TripConfig 持久化与仓库（批次 3 第一阶段，sonnet 审阅修订）：
//  - 写操作经 persistence.mutate() 原子读改写（DataStore.edit{} / Mutex），消除并发丢更新；
//  - 区分「不存在」（→ 空列表，不写回）与「读失败 / 整串脏 JSON」（→ 向上抛 ConfigFormatException，
//    mutate 不写回，绝不回落默认覆盖用户数据）；
//  - decode 按元素容错：单个脏元素丢弃、其余保留（缺字段元素按脏处理）；
//  - 覆盖前把原串备份到 trips_backup key。

/** 整串 JSON 不合法（不是合法数组等）：上层不得回落默认并写回。 */
class ConfigFormatException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** 原子配置快照：行程列表 + 随每次实际写入递增的列表世代号（旧存储缺键视为 0）。 */
data class VersionedTrips(
    val trips: List<TripConfig> = emptyList(),
    val generation: Long = 0L,
)

/**
 * 行程配置的持久化接缝。
 * - [readRaw] 返回 null 表示「不存在」；底层读失败直接抛异常。
 * - [mutate] 原子读改写：收到旧串（可为 null），返回新串写入；返回 null / 抛异常则不写。
 *   覆盖前由实现负责把旧串备份到备份 key。
 */
interface TripConfigPersistence {
    suspend fun readRaw(): String?
    suspend fun writeRaw(json: String)
    suspend fun mutate(transform: suspend (String?) -> String?): String?

    suspend fun readVersioned(): VersionedTrips =
        VersionedTrips(readRaw()?.let(TripConfigCodec::decodeList).orEmpty(), 0L)

    /** Production persistence writes the sequence alongside the new configuration. */
    suspend fun mutateVersioned(transform: (String?, Long) -> Pair<String, Long>) =
        mutate { old ->
            val (next, sequence) = transform(old, fallbackSequence.incrementAndGet())
            fallbackSequence.accumulateAndGet(sequence, ::maxOf)
            next
        }
}

private val fallbackSequence = AtomicLong(System.currentTimeMillis())

private val Context.tripConfigStore by preferencesDataStore(name = "miwidget_trip_config")

private val TripConfigKey = stringPreferencesKey("trips")
private val TripSequenceKey = longPreferencesKey("trip_revision_sequence")
private val TripGenerationKey = longPreferencesKey("trips_generation")
private val TripConfigBackupKey = stringPreferencesKey("trips_backup")

/** 生产实现：Preferences DataStore；mutate 走 edit{} 原子读改写 + 备份 + 列表世代号。 */
class DataStoreTripConfigPersistence internal constructor(
    private val store: DataStore<Preferences>,
    private val lock: Mutex = ConfigLocks.tripAndEndpoint,
) : TripConfigPersistence {
    constructor(context: Context) : this(context.tripConfigStore, ConfigLocks.tripAndEndpoint)

    override suspend fun readRaw(): String? =
        store.data.first()[TripConfigKey]

    override suspend fun readVersioned(): VersionedTrips = decodeVersioned(store.data.first())

    internal fun changes(): Flow<List<TripConfig>> = changesVersioned().map { it.trips }

    internal fun changesVersioned(): Flow<VersionedTrips> = store.data.map(::decodeVersioned)

    private fun decodeVersioned(prefs: Preferences): VersionedTrips = VersionedTrips(
        trips = prefs[TripConfigKey]?.let(TripConfigCodec::decodeList).orEmpty(),
        generation = prefs[TripGenerationKey] ?: 0L,
    )

    override suspend fun mutateVersioned(transform: (String?, Long) -> Pair<String, Long>): String =
        lock.withLock {
            val prefs = store.edit { prefs ->
                val old = prefs[TripConfigKey]
                val (next, sequence) = transform(old, prefs[TripSequenceKey] ?: 0)
                if (old != null) prefs[TripConfigBackupKey] = old
                prefs[TripConfigKey] = next
                prefs[TripSequenceKey] = sequence
                prefs[TripGenerationKey] = (prefs[TripGenerationKey] ?: 0L) + 1L
            }
            checkNotNull(prefs[TripConfigKey])
        }

    override suspend fun writeRaw(json: String) {
        mutate { json }
    }

    override suspend fun mutate(transform: suspend (String?) -> String?): String? =
        lock.withLock {
            var written: String? = null
            store.edit { prefs ->
                val old = prefs[TripConfigKey]
                val next = transform(old) ?: return@edit
                if (old != null) prefs[TripConfigBackupKey] = old
                prefs[TripConfigKey] = next
                prefs[TripGenerationKey] = (prefs[TripGenerationKey] ?: 0L) + 1L
                written = next
            }
            written
        }
}

/**
 * 行程配置仓库：读全量 / 增 / 删 / 改。
 * 读：不存在 → 空列表（不写回）；整串脏 → [ConfigFormatException]；单元素脏 → 丢弃该元素。
 * 写：全部经 [mutate] 原子读改写。
 */
class ConfigRepository(private val persistence: TripConfigPersistence) {

    /** 读全量；null（不存在）→ 空列表（不写回）；整串脏 JSON → [ConfigFormatException]。 */
    suspend fun trips(): List<TripConfig> =
        decodeOrEmpty(persistence.readRaw())

    /** 原子读取列表及列表世代号（读配置启动校验用）。 */
    suspend fun tripsVersioned(): VersionedTrips =
        persistence.readVersioned()

    /** 新增（追加到列表尾）。 */
    suspend fun add(trip: TripConfig): List<TripConfig> = mutate("add ${trip.name}") { it + trip }

    /** 导入 = 新增：在原子读改写内换 id / 去重名（读到的是最新列表，不会与并发写交错）。 */
    suspend fun importTrip(trip: TripConfig): List<TripConfig> = mutate("import ${trip.name}") { list ->
        list + TripTransfer.prepareImport(trip, list)
    }

    /** 按 id 覆盖保存（不存在则追加）。 */
    suspend fun save(trip: TripConfig): List<TripConfig> = mutate("save ${trip.name}") { list ->
        val idx = list.indexOfFirst { it.id == trip.id }
        if (idx >= 0) list.toMutableList().apply { set(idx, trip) } else list + trip
    }

    /** 按 id 删除。 */
    suspend fun delete(id: String): List<TripConfig> = mutate("delete $id") { list ->
        list.filterNot { it.id == id }
    }

    /** 复制结果：全量列表 + 本次新创建的副本（源行程不存在时为 null）。 */
    data class DuplicateResult(val trips: List<TripConfig>, val created: TripConfig?)

    /** 复制行程 = 新增（在原子读改写内按最新列表换 id / 去重名，保留初始版本 0）；id 不存在 → `created == null`。 */
    suspend fun duplicateWithResult(id: String): DuplicateResult {
        var createdId: String? = null
        val trips = mutate("duplicate $id", keepInitialZero = true) { list ->
            val source = list.firstOrNull { it.id == id } ?: return@mutate list
            val copy = TripTransfer.prepareDuplicate(source, list)
            createdId = copy.id
            list + copy
        }
        return DuplicateResult(trips, createdId?.let { cid -> trips.firstOrNull { it.id == cid } })
    }

    /** 复制行程（便捷返回全量列表）。 */
    suspend fun duplicate(id: String): List<TripConfig> = duplicateWithResult(id).trips

    private suspend fun mutate(
        op: String,
        keepInitialZero: Boolean = false,
        transform: (List<TripConfig>) -> List<TripConfig>,
    ): List<TripConfig> {
        var result: List<TripConfig>? = null
        persistence.mutateVersioned { old, sequence ->
            // 读失败/脏串在此抛出 → mutate 不写；null（不存在）以空列表为底
            val base = decodeOrEmpty(old)
            val byId = base.associateBy { it.id }
            var revision = maxOf(sequence, base.maxOfOrNull { it.revision } ?: 0)
            val next = transform(base).map { trip ->
                val previous = byId[trip.id]
                when {
                    previous != null && trip.copy(revision = previous.revision) == previous -> previous
                    previous == null && keepInitialZero && trip.revision == 0L -> trip
                    else -> trip.copy(revision = ++revision)
                }
            }
            result = next
            TripConfigCodec.encode(next) to revision
        }
        val next = result!!
        DebugLog.log("ConfigRepository", "$op: persisted")
        return next
    }

    private fun decodeOrEmpty(raw: String?): List<TripConfig> =
        raw?.let { TripConfigCodec.decodeList(it) } ?: emptyList()

    companion object {
        fun fromContext(context: Context): ConfigRepository =
            ConfigRepository(DataStoreTripConfigPersistence(context.applicationContext))
    }
}

/** 内存实现（单测）：Mutex 串行化读改写，模拟 DataStore 语义。 */
class MemTripConfigPersistence : TripConfigPersistence {
    private val mutex = Mutex()
    var raw: String? = null
    var backup: String? = null
    private var sequence = 0L
    private var generation = 0L

    override suspend fun readVersioned(): VersionedTrips = mutex.withLock {
        VersionedTrips(raw?.let(TripConfigCodec::decodeList).orEmpty(), generation)
    }

    override suspend fun mutateVersioned(transform: (String?, Long) -> Pair<String, Long>): String =
        mutex.withLock {
            val (next, revision) = transform(raw, sequence)
            raw?.let { backup = it }
            raw = next
            sequence = revision
            generation++
            next
        }

    override suspend fun readRaw(): String? = mutex.withLock { raw }

    override suspend fun writeRaw(json: String) {
        mutex.withLock {
            raw?.let { backup = it }
            raw = json
            generation++
        }
    }

    override suspend fun mutate(transform: suspend (String?) -> String?): String? = mutex.withLock {
        val old = raw
        val next = transform(old) ?: return@withLock null
        if (old != null) backup = old
        raw = next
        generation++
        next
    }
}
