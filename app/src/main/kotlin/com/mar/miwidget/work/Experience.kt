package com.mar.miwidget.work

import android.content.Context
import com.mar.miwidget.client.chelaile.queryLine
import com.mar.miwidget.client.quota.QuotaQueries
import com.mar.miwidget.config.ConfigLocks
import com.mar.miwidget.config.DataStoreTripConfigPersistence
import com.mar.miwidget.config.QuotaDisplaySettings
import com.mar.miwidget.config.QuotaSettings
import com.mar.miwidget.config.QuotaSettings.EndpointRead
import com.mar.miwidget.config.TripConfigCodec
import com.mar.miwidget.data.BusConfig
import com.mar.miwidget.data.OpenIntent
import com.mar.miwidget.data.Period
import com.mar.miwidget.data.ProjectionInput
import com.mar.miwidget.data.QuotaItemRow
import com.mar.miwidget.data.ResourceKey
import com.mar.miwidget.data.StateStore
import com.mar.miwidget.data.retryReads
import com.mar.miwidget.data.toUi
import com.mar.miwidget.debuglog.DebugLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

interface RequestCoordinator {
    /** 非挂起入口。接纳后执行者归应用作用域所有。 */
    fun request(context: Context, key: ResourceKey, intent: OpenIntent)
    fun cancel(context: Context, key: ResourceKey)
}

object Experience : RequestCoordinator {
    internal val configLock get() = ConfigLocks.tripAndEndpoint
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var widgetSignal: (Context) -> Unit = {}

    @Volatile
    private var engine: ExperienceEngine? = null

    /** 由组合根（`MiwidgetApplication`）注入小组件宿主刷新回调，避免 `work` 反向依赖 `ui*`。 */
    internal fun bindWidgetSignal(signal: (Context) -> Unit) {
        widgetSignal = signal
    }

    private fun engine(context: Context): ExperienceEngine = engine ?: synchronized(this) {
        engine ?: createEngine(context.applicationContext).also { engine = it }
    }

    private fun createEngine(app: Context): ExperienceEngine {
        val trips = DataStoreTripConfigPersistence(app)
        val client by lazy { BusHttp.newChelaileClient() }
        val coordinator = ExperienceEngine(
            scope = scope,
            lock = configLock,
            update = { StateStore.update(app, it) },
            readTrips = { trips.readRaw()?.let(TripConfigCodec::decodeList).orEmpty() },
            readEndpoint = { QuotaSettings.readVersioned(app) },
            readDisplay = { QuotaDisplaySettings.readConfigOrNull(app) },
            queryBusLine = { client.queryLine(BusConfig.requestOf(it)) },
            queryQuota = {
                QuotaQueries.query(it.endpoint.url, it.endpoint.token, it.revision) { message ->
                    DebugLog.log("QuotaClient", message)
                }.toUi(0)
            },
            notify = { widgetSignal(app) },
            schedule = { plan, renderChanged, fetchChanged ->
                if (renderChanged) plan.nextRenderAt?.let { RerenderScheduler.schedule(app, it) }
                    ?: RerenderScheduler.cancel(app)
                if (fetchChanged) plan.nextFetchAt?.let { TimepointScheduler.schedule(app, it) }
                    ?: TimepointScheduler.cancel(app)
            },
        )
        scope.launch { trips.changes().retryReads().collect { coordinator.reconcile() } }
        scope.launch { QuotaSettings.changes(app).retryReads().collect { coordinator.reconcile() } }
        scope.launch { StateStore.flow(app).collect { coordinator.reconcile() } }
        scope.launch {
            QuotaDisplaySettings.configFlow(app).collect { coordinator.reloadDisplay() }
        }
        return coordinator
    }

    fun inputs(context: Context): StateFlow<ProjectionInput> = engine(context).inputs

    internal suspend fun editQuotaDisplay(
        context: Context,
        revision: Long,
        id: String,
        optimistic: ((QuotaDisplaySettings.DisplayConfig) -> QuotaDisplaySettings.DisplayConfig)? = null,
        write: suspend (List<QuotaItemRow>) -> QuotaDisplaySettings.DisplayConfig,
    ) = engine(context).editQuotaDisplay(revision, id, optimistic, write)

    override fun request(context: Context, key: ResourceKey, intent: OpenIntent) {
        if (intent != OpenIntent.OpenOnly) engine(context).submit(key, intent)
    }

    override fun cancel(context: Context, key: ResourceKey) = engine(context).cancel(key)

    internal fun start(context: Context) { engine(context) }

    internal suspend fun reconcile(context: Context, fetch: Boolean = false, clockChanged: Boolean = false) =
        scope.async { engine(context).reconcile(fetch = fetch, clockChanged = clockChanged) }.await()

    internal suspend fun render(context: Context) = engine(context).render()

    internal suspend fun changeEndpoint(context: Context, write: suspend () -> EndpointRead) =
        engine(context).changeEndpoint(write)

    internal suspend fun saveQuotaEndpoint(context: Context, url: String, token: String): QuotaSettings.WriteResult =
        QuotaSettings.saveBoth(context, url, token) { changeEndpoint(context, it) }

    internal suspend fun clearQuotaEndpoint(context: Context): QuotaSettings.WriteResult =
        QuotaSettings.clear(context) { changeEndpoint(context, it) }

    internal fun requestQuota(context: Context, intent: OpenIntent) =
        engine(context).submit(null, intent)

    internal fun requestBus(context: Context, period: Period, start: Long) =
        engine(context).submitLegacyBus(period.id, start)

    internal suspend fun fetchQuota(context: Context) =
        scope.async { engine(context).admit(null, OpenIntent.RefreshNow) }.await()?.join() ?: Unit

    internal suspend fun fetchBus(context: Context, period: Period, start: Long) =
        scope.async {
            engine(context).admit(ResourceKey.Bus(period.id, start), OpenIntent.RefreshNow, legacyBus = true)
        }.await()?.join() ?: Unit
}
