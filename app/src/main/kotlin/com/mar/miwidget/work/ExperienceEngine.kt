package com.mar.miwidget.work

import com.mar.miwidget.client.chelaile.LineRealtime
import com.mar.miwidget.config.ConfigFormatException
import com.mar.miwidget.config.QuotaDisplaySettings
import com.mar.miwidget.config.QuotaSettings.EndpointRead
import com.mar.miwidget.config.TripConfig
import com.mar.miwidget.data.Attempt
import com.mar.miwidget.data.BusBatch
import com.mar.miwidget.data.BusConfig
import com.mar.miwidget.data.BusEntry
import com.mar.miwidget.data.BusLineCfg
import com.mar.miwidget.data.BusPeriodCfg
import com.mar.miwidget.data.Entry
import com.mar.miwidget.data.Failure
import com.mar.miwidget.data.Freshness
import com.mar.miwidget.data.OpenIntent
import com.mar.miwidget.data.ProjectionInput
import com.mar.miwidget.data.QuotaDisplayResolver
import com.mar.miwidget.data.QuotaItemRow
import com.mar.miwidget.data.QuotaSnapshot
import com.mar.miwidget.data.ResourceKey
import com.mar.miwidget.data.UiState
import com.mar.miwidget.data.WakePlan
import com.mar.miwidget.data.WakePlanning
import com.mar.miwidget.data.blocksAutomaticQuota
import com.mar.miwidget.data.canOpen
import com.mar.miwidget.data.canOpenQuota
import com.mar.miwidget.data.failed
import com.mar.miwidget.data.mirror
import com.mar.miwidget.data.quotaDueAt
import com.mar.miwidget.data.quotaError
import com.mar.miwidget.data.reconcileBus
import com.mar.miwidget.data.reconcileQuota
import com.mar.miwidget.data.recoverOrphans
import com.mar.miwidget.data.toPeriod
import com.mar.miwidget.data.withBus
import com.mar.miwidget.data.withChangedIds
import com.mar.miwidget.debuglog.DebugLog
import com.mar.miwidget.retry.exponentialBackoffMs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.time.ZoneId
import java.util.UUID
import kotlin.random.Random

/** 单一状态协调器：串行化配置对账、后台拉取、写回及唤醒调度（`Experience` 的核心可单测状态机）。 */
internal class ExperienceEngine(
    private val scope: CoroutineScope,
    private val lock: Mutex = Mutex(),
    private val update: suspend ((UiState) -> UiState) -> UiState,
    private val readTrips: suspend () -> List<TripConfig>,
    private val readEndpoint: suspend () -> EndpointRead,
    private val readDisplay: suspend () -> QuotaDisplaySettings.DisplayConfig?,
    private val queryBusLine: suspend (BusLineCfg) -> LineRealtime,
    private val queryQuota: suspend (EndpointRead.Valid) -> QuotaSnapshot,
    private val notify: () -> Unit = {},
    private val schedule: (WakePlan, Boolean, Boolean) -> Unit = { _, _, _ -> },
    private val now: () -> Long = System::currentTimeMillis,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
    private val jitter: (Long) -> Long = { Random.nextLong(it / 10 + 1) },
) {
    private data class Running(val id: String, val job: Job)

    private data class Config(
        val trips: List<TripConfig>?,
        val endpoint: EndpointRead,
        val at: Long,
        val zone: ZoneId,
    ) {
        val periods = trips?.map { it.toPeriod() }
        val queryable = trips?.filter { it.lines.isNotEmpty() }?.mapTo(mutableSetOf()) { it.id }
    }

    private val mutableInputs = MutableStateFlow(ProjectionInput())
    val inputs = mutableInputs.asStateFlow()

    /** 最近一次读到的显示设置；null = 尚未读到（ProjectionInput.quotaDisplay 随之为 null → Reading）。 */
    private var displayConfig: QuotaDisplaySettings.DisplayConfig? = null
    private val commands = Channel<suspend () -> Unit>(Channel.UNLIMITED)
    private val running = mutableMapOf<ResourceKey, Running>()
    private var previousPlan: WakePlan? = null

    init {
        scope.launch {
            for (command in commands) {
                try {
                    command()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    DebugLog.log("Experience", "request command failed: ${e.javaClass.simpleName}")
                }
            }
        }
    }

    fun submit(key: ResourceKey?, intent: OpenIntent) {
        commands.trySend { admit(key, intent) }
    }

    fun submitLegacyBus(id: String, start: Long) {
        commands.trySend { admit(ResourceKey.Bus(id, start), OpenIntent.RefreshNow, legacyBus = true) }
    }

    fun cancel(key: ResourceKey) {
        commands.trySend { withdraw(key) }
    }

    suspend fun reloadDisplay() = transaction {
        readDisplay()?.let(::applyDisplay)
    }

    /** 持有配置锁：校验凭证世代与当前项，写盘后立即发布该事务的结果。 */
    suspend fun editQuotaDisplay(
        revision: Long,
        id: String,
        optimistic: ((QuotaDisplaySettings.DisplayConfig) -> QuotaDisplaySettings.DisplayConfig)?,
        write: suspend (List<QuotaItemRow>) -> QuotaDisplaySettings.DisplayConfig,
    ) = transaction {
        val input = mutableInputs.value
        val state = input.state ?: return@transaction
        if (input.quotaConfigured != true || state.endpointRevision != revision ||
            input.quotaDisplay?.items?.none { it.id == id } != false
        ) return@transaction
        val endpoint = readEndpoint() as? EndpointRead.Valid ?: return@transaction
        if (endpoint.revision != revision) return@transaction
        val previous = displayConfig ?: return@transaction
        if (optimistic != null) publishDisplay(optimistic(previous))
        val saved = try {
            write(state.quotaEntry?.snapshot?.items.orEmpty())
        } catch (e: Exception) {
            if (optimistic != null) publishDisplay(previous)
            throw e
        }
        applyDisplay(saved)
    }

    private fun publishDisplay(config: QuotaDisplaySettings.DisplayConfig) {
        displayConfig = config
        mutableInputs.value = withDisplay(mutableInputs.value)
    }

    private fun applyDisplay(config: QuotaDisplaySettings.DisplayConfig) {
        publishDisplay(config)
        if (mutableInputs.value.state == null) return
        val next = WakePlanning.plan(mutableInputs.value, now(), zone())
        applyRenderPlan(next.nextRenderAt)
    }

    private fun withDisplay(input: ProjectionInput): ProjectionInput =
        input.copy(quotaDisplay = displayConfig?.let { config ->
            val snapshot = input.state?.quotaEntry?.snapshot.takeIf { input.quotaConfigured == true }
            QuotaDisplayResolver.resolve(config, snapshot?.items.orEmpty())
        })

    suspend fun changeEndpoint(write: suspend () -> EndpointRead) = transaction {
        // Once the credential write starts, finish invalidation even if the settings screen closes.
        withContext(NonCancellable) {
            val endpoint = write()
            val config = readConfig(endpoint)
            val state = store(config)
            if (state == null) {
                invalidateEndpointInMemory(endpoint)
                publish(config, null)
                throw IOException("quota state reconciliation failed")
            }
            val next = if (endpoint is EndpointRead.Valid) {
                accept(config, state, ResourceKey.Quota(endpoint.revision), OpenIntent.RefreshNow)
            } else state
            publish(config, next)
        }
    }

    private fun invalidateEndpointInMemory(endpoint: EndpointRead) {
        val revision = when (endpoint) {
            is EndpointRead.Valid -> endpoint.revision
            is EndpointRead.Missing -> endpoint.revision
            EndpointRead.ReadFailed -> return
        }
        val configured = endpoint is EndpointRead.Valid
        val stale = running.keys.filterIsInstance<ResourceKey.Quota>().filter { !configured || it.endpointRevision != revision }
        stale.forEach { running.remove(it)?.job?.cancel() }
        val previous = mutableInputs.value
        val state = previous.state?.reconcileQuota(revision, configured, now())
        mutableInputs.value = withDisplay(previous.copy(state = state, quotaConfigured = configured))
    }

    suspend fun reconcile(fetch: Boolean = false, clockChanged: Boolean = false) = transaction {
        val config = readConfig()
        var state = store(config)
        // 公交自动拉取已停用：只有额度有到期自动查询
        if (fetch && state != null && config.endpoint is EndpointRead.Valid &&
            state.quotaEntry.quotaDueAt(config.at) == config.at
        ) {
            state = accept(config, state, ResourceKey.Quota(config.endpoint.revision), OpenIntent.RefreshNow)
        }
        publish(config, state, forceFetch = fetch || clockChanged, forceRender = clockChanged)
        if (clockChanged) tick()
    }

    suspend fun render() = transaction {
        val previous = mutableInputs.value
        if (previous.state == null || previous.periods == null ||
            previous.quotaConfigured == null || previous.quotaDisplay == null
        ) {
            val config = readConfig()
            publishInputs(config, store(config))
        }
        val input = mutableInputs.value
        val plan = WakePlanning.plan(input, now(), zone())
        applyRenderPlan(plan.nextRenderAt, force = true)
        tick()
    }

    suspend fun admit(
        key: ResourceKey?,
        intent: OpenIntent,
        legacyBus: Boolean = false,
    ): Job? {
        if (intent == OpenIntent.OpenOnly) return null
        return transaction {
            val config = readConfig()
            val state = store(config)
            val actual = when {
                key == null -> (config.endpoint as? EndpointRead.Valid)?.let { ResourceKey.Quota(it.revision) }
                legacyBus && key is ResourceKey.Bus -> config.trips?.firstOrNull { it.id == key.tripId }
                    ?.let { key.copy(revision = it.revision) }
                else -> key
            }
            val next = if (actual != null && state != null) accept(config, state, actual, intent) else state
            publish(config, next)
            running[actual]?.job
        }
    }

    suspend fun withdraw(key: ResourceKey) = transaction {
        val current = running[key] ?: return@transaction
        val config = readConfig()
        val next = store(config) { state ->
            when (key) {
                is ResourceKey.Bus -> {
                    val bus = state.busEntries.firstOrNull { it.key == key }
                    if (bus?.entry?.attempt?.requestId != current.id) state
                    else state.withBus(bus.copy(entry = bus.entry.copy(attempt = null), partial = null))
                }
                is ResourceKey.Quota -> if (state.quotaEntry?.attempt?.requestId == current.id) {
                    state.copy(quotaEntry = state.quotaEntry.copy(attempt = null))
                } else state
            }
        }
        publish(config, next)
    }

    /** Only called with the config lock held. New workers wait for that lock to be released. */
    private suspend fun accept(config: Config, state: UiState, key: ResourceKey, intent: OpenIntent): UiState {
        if (running.containsKey(key)) return state
        val trip = if (key is ResourceKey.Bus) config.trips?.firstOrNull {
            it.id == key.tripId && it.revision == key.revision
        } else null
        val busConfig = trip?.let(BusConfig::cfgOf)
        val endpoint = config.endpoint as? EndpointRead.Valid
        val busKey = key as? ResourceKey.Bus
        val batch = if (busKey != null) {
            // 没有时窗：任何合法起点（> 0）的选择键都可手动查询
            if (busKey.tripId.isBlank() || busConfig == null || busKey.slotStart <= 0) return state
            BusBatch(busConfig, busKey.slotStart)
        } else {
            if (key != ResourceKey.Quota(endpoint?.revision ?: return state)) return state
            null
        }
        val attempt = Attempt(UUID.randomUUID().toString(), config.at)
        val admitted = store(config) { current ->
            when (key) {
                is ResourceKey.Bus -> {
                    val bus = current.busEntries.firstOrNull { it.key == key } ?: BusEntry(key)
                    val old = bus.entry
                    if (current.tripRevisions[key.tripId] != key.revision || old.attempt != null ||
                        (intent == OpenIntent.OpenIfStale && !old.canOpen(old.snapshot?.queriedAt, Freshness.BUS_FRESH_MS, config.at))
                    ) current
                    else current.withBus(bus.copy(
                        entry = old.copy(attempt = attempt),
                        autoWork = null,
                        partial = checkNotNull(batch).snapshot(config.at),
                    ))
                }
                is ResourceKey.Quota -> {
                    val old = current.quotaEntry ?: return@store current
                    if (current.endpointRevision != key.endpointRevision || old.attempt != null ||
                        (intent == OpenIntent.OpenIfStale && !old.canOpenQuota(config.at))
                    ) current
                    else current.copy(quotaEntry = old.copy(attempt = attempt))
                }
            }
        } ?: return state
        if (admitted.attemptOf(key)?.requestId == attempt.requestId) {
            val worker = scope.launch(start = CoroutineStart.LAZY) {
                lock.withLock { /* Wait for persistence and registration. */ }
                if (batch != null) runBus(checkNotNull(busKey), attempt.requestId, checkNotNull(busConfig), batch)
                else runQuota(key as ResourceKey.Quota, attempt.requestId, checkNotNull(endpoint))
            }
            running[key] = Running(attempt.requestId, worker)
            worker.start()
        }
        return admitted
    }

    private suspend fun runBus(key: ResourceKey.Bus, id: String, config: BusPeriodCfg, batch: BusBatch) = coroutineScope {
        // The channel preserves response order even if publishing the preceding response is waiting on storage.
        val replies = Channel<LineReply>(config.lines.size)
        config.lines.forEachIndexed { index, line ->
            launch {
                val result = networkResult { queryBusLine(line) }
                replies.send(LineReply(index, result, now()))
            }
        }
        repeat(config.lines.size) {
            val (index, result, receivedAt) = replies.receive()
            batch.record(index, result, receivedAt)
            val snapshot = batch.snapshot(receivedAt)
            val progress = checkNotNull(snapshot.progress)
            val committed = commit(key, id) { state, at ->
                val bus = state.busEntries.first { it.key == key }
                val next = when {
                    progress.pendingIndices.isNotEmpty() -> bus.copy(partial = snapshot)
                    progress.failedIndices.size == progress.total -> bus.copy(
                        entry = bus.entry.failed(snapshot.failedLines.first().kind, at, jitter),
                        autoWork = null,
                        partial = null,
                        failedLines = snapshot.failedLines,
                    )
                    else -> bus.copy(
                        entry = Entry(snapshot = snapshot.copy(progress = null)),
                        autoWork = null,
                        partial = null,
                        failedLines = emptyList(),
                    )
                }
                state.withBus(next)
            }
            if (!committed) {
                coroutineContext.cancel()
                return@coroutineScope
            }
        }
    }

    private data class LineReply(val index: Int, val result: Result<LineRealtime>, val receivedAt: Long)

    private suspend fun runQuota(key: ResourceKey.Quota, id: String, endpoint: EndpointRead.Valid) {
        val result = networkResult { queryQuota(endpoint) }
        val queriedAt = now()
        commit(key, id) { state, at ->
            val old = checkNotNull(state.quotaEntry)
            val snapshot = result.getOrNull()?.copy(queriedAt = queriedAt)?.withChangedIds(old.snapshot)
            val next = if (snapshot != null) {
                Entry(snapshot = snapshot, nextAttemptAt = queriedAt + Freshness.QUOTA_FRESH_MS)
            } else {
                val error = quotaError(result.exceptionOrNull() as Exception, at)
                if (Failure(error.kind).blocksAutomaticQuota()) old.copy(
                    attempt = null, lastFailure = Failure(error.kind, at), nextAttemptAt = null,
                ) else old.failed(error.kind, at, jitter)
            }
            state.copy(quotaEntry = next)
        }
    }

    private suspend fun commit(key: ResourceKey, id: String, transform: (UiState, Long) -> UiState): Boolean {
        var retries = 0
        while (true) {
            val committed = transaction {
                if (running[key]?.id != id) return@transaction false
                val config = readConfig()
                val known = when (key) {
                    is ResourceKey.Bus -> config.trips != null
                    is ResourceKey.Quota -> config.endpoint != EndpointRead.ReadFailed
                }
                if (!known) return@transaction null
                var accepted = false
                val state = store(config, response = key to id) { current ->
                    val revisionMatches = when (key) {
                        is ResourceKey.Bus -> current.tripRevisions[key.tripId] == key.revision
                        is ResourceKey.Quota -> current.endpointRevision == key.endpointRevision &&
                            config.endpoint is EndpointRead.Valid
                    }
                    if (!revisionMatches || current.attemptOf(key)?.requestId != id) current
                    else {
                        accepted = true
                        transform(current, config.at)
                    }
                }
                if (state == null) return@transaction null
                if (accepted) publish(config, state)
                accepted
            }
            if (committed != null) return committed
            delay(exponentialBackoffMs(retries))
            retries = (retries + 1).coerceAtMost(5)
        }
    }

    private suspend fun readConfig(endpoint: EndpointRead? = null): Config {
        if (displayConfig == null) {
            readDisplay()?.let { config ->
                displayConfig = config
                mutableInputs.value = withDisplay(mutableInputs.value)
            }
        }
        val trips = try {
            readTrips()
        } catch (_: IOException) {
            null
        } catch (_: ConfigFormatException) {
            null
        }
        return Config(trips, endpoint ?: readEndpoint(), now(), zone())
    }

    private suspend fun store(
        config: Config,
        response: Pair<ResourceKey, String>? = null,
        transform: (UiState) -> UiState = { it },
    ): UiState? {
        val state = try {
            update { previous ->
                if (response != null) {
                    val (key, id) = response
                    val revisionMatches = when (key) {
                        is ResourceKey.Bus -> config.trips?.any { it.id == key.tripId && it.revision == key.revision } == true
                        is ResourceKey.Quota -> (config.endpoint as? EndpointRead.Valid)?.revision == key.endpointRevision
                    }
                    if (!revisionMatches || previous.attemptOf(key)?.requestId != id) return@update previous
                }
                val bus = config.trips?.let { previous.reconcileBus(it, config.at, config.zone) } ?: previous
                val aligned = when (val endpoint = config.endpoint) {
                    is EndpointRead.Valid -> bus.reconcileQuota(endpoint.revision, true, config.at)
                    is EndpointRead.Missing -> bus.reconcileQuota(endpoint.revision, false, config.at)
                    EndpointRead.ReadFailed -> bus
                }
                val activeIds = running.values.filterNot { it.job.isCompleted }.mapTo(mutableSetOf()) { it.id }
                if (config.trips == null) aligned.busEntries.mapNotNullTo(activeIds) { it.entry.attempt?.requestId }
                if (config.endpoint == EndpointRead.ReadFailed) aligned.quotaEntry?.attempt?.let { activeIds += it.requestId }
                val restored = aligned.recoverOrphans(activeIds, config.at)
                val prepared = if (config.trips != null) prepareWindows(restored, config) else restored
                transform(prepared).mirror(config.periods, config.at, config.zone)
            }
        } catch (_: IOException) {
            return null
        }
        val iterator = running.iterator()
        while (iterator.hasNext()) {
            val (key, task) = iterator.next()
            if ((response == null || response.first == key) && state.attemptOf(key)?.requestId != task.id) {
                iterator.remove()
                if (task.id != response?.second) task.job.cancel()
            }
        }
        return state
    }

    /**
     * 公交自动调度已停用（没有时窗可认领）：只做条目整理——保留手动选定的键、进行中的查询，
     * 以及每个行程最近 2 次的历史快照，其余裁掉，避免持久化状态无限增长。
     */
    private fun prepareWindows(state: UiState, config: Config): UiState {
        val entries = state.busEntries.associateByTo(linkedMapOf()) { it.key }
        val focus = state.busFocus?.let { ResourceKey.Bus(it.period.id, it.start, state.tripRevisions[it.period.id] ?: 0) }
        val recent = entries.values.filter {
            it.key != focus && it.entry.attempt == null
        }.groupBy { it.key.tripId }.values.flatMap { group -> group.sortedByDescending { it.key.slotStart }.take(2) }
        val keep = recent.mapTo(mutableSetOf()) { it.key }
        return state.copy(busEntries = entries.values.filter {
            it.key == focus || it.entry.attempt != null || it.key in keep
        })
    }

    private fun publish(config: Config, state: UiState?, forceFetch: Boolean = false, forceRender: Boolean = false) {
        val available = publishInputs(config, state)
        val plannable = available.copy(
            state = available.state.takeIf { state != null },
            queryableTripIds = config.queryable.orEmpty(),
            quotaConfigured = config.endpoint is EndpointRead.Valid,
        )
        val plan = WakePlanning.plan(plannable, config.at, config.zone)
        val review = if (state == null || running.isNotEmpty()) {
            // Streams recover failed reads. This alarm covers failed writes and process loss mid-request.
            previousPlan?.nextFetchAt?.takeIf { it in (config.at + 1)..(config.at + 30_000) }
                ?: config.at + 30_000
        } else null
        val due = listOfNotNull(plan.nextFetchAt, review).minOrNull()
        val armed = previousPlan?.nextFetchAt
        val fetchAt = if (!forceFetch && due != null && armed != null && armed <= config.at && due <= config.at) armed else due
        applyPlan(plan.copy(nextFetchAt = fetchAt), forceRender, forceFetch)
    }

    private fun publishInputs(config: Config, state: UiState?): ProjectionInput {
        val previous = mutableInputs.value
        if (state == null) return previous
        return withDisplay(previous.copy(
            state = state.withVerifiedEndpoint(config.endpoint, previous),
            periods = config.periods ?: previous.periods,
            queryableTripIds = config.queryable ?: previous.queryableTripIds,
            lineNames = config.trips?.associate { it.id to it.lines.map { line -> line.name } } ?: previous.lineNames,
            quotaConfigured = when (config.endpoint) {
                is EndpointRead.Valid -> true
                is EndpointRead.Missing -> false
                EndpointRead.ReadFailed -> previous.quotaConfigured
            },
        )).also { mutableInputs.value = it }
    }

    private fun UiState.withVerifiedEndpoint(endpoint: EndpointRead, previous: ProjectionInput): UiState {
        if (endpoint != EndpointRead.ReadFailed) return this
        return copy(
            endpointRevision = previous.state?.endpointRevision ?: 0,
            quotaEntry = previous.state?.quotaEntry,
            quota = previous.state?.quota,
        )
    }

    private fun applyPlan(plan: WakePlan, forceRender: Boolean = false, forceFetch: Boolean = false) {
        val previous = previousPlan
        val renderChanged = forceRender || previous == null || previous.nextRenderAt != plan.nextRenderAt
        val fetchChanged = forceFetch || previous == null || previous.nextFetchAt != plan.nextFetchAt
        if (renderChanged || fetchChanged) schedule(plan, renderChanged, fetchChanged)
        previousPlan = plan
    }

    private fun applyRenderPlan(nextRenderAt: Long?, force: Boolean = false) {
        val previous = previousPlan
        if (force || previous == null || previous.nextRenderAt != nextRenderAt) {
            schedule(WakePlan(nextRenderAt, previous?.nextFetchAt), true, false)
        }
        // A render alarm cannot infer whether a fetch alarm is armed after a process restart.
        previousPlan = previous?.copy(nextRenderAt = nextRenderAt)
    }

    private fun tick() {
        mutableInputs.value = mutableInputs.value.copy(renderEpoch = mutableInputs.value.renderEpoch + 1)
    }

    private suspend fun <T> transaction(block: suspend () -> T): T {
        var changed = false
        try {
            return lock.withLock {
                val before = mutableInputs.value
                try {
                    block()
                } finally {
                    changed = mutableInputs.value != before
                }
            }
        } finally {
            if (changed) notify()
        }
    }

    private fun UiState.attemptOf(key: ResourceKey): Attempt? = when (key) {
        is ResourceKey.Bus -> busEntries.firstOrNull { it.key == key }?.entry?.attempt
        is ResourceKey.Quota -> quotaEntry?.attempt?.takeIf { endpointRevision == key.endpointRevision }
    }

    private suspend fun <T> networkResult(query: suspend () -> T): Result<T> = try {
        Result.success(query())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }
}
