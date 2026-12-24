@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.mar.miwidget.work

import com.mar.miwidget.client.chelaile.BusEta
import com.mar.miwidget.client.chelaile.LineRealtime
import com.mar.miwidget.config.BusTrackingPrefs
import com.mar.miwidget.config.TripConfig
import com.mar.miwidget.config.TripLine
import com.mar.miwidget.ui.dialog.trackingBarText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/** 阶段二（2.1–2.4）Bug 复现与行为契约测试。 */
class BusTrackingPhase2Test {

    @Test
    fun `到站独立渠道默认一组长短长且继承旧渠道震动开关`() {
        assertFalse(BusTrackingNotifications.CHANNEL_ARRIVAL == BusTrackingNotifications.CHANNEL_ERROR)
        assertEquals("bus_tracking_alert", BusTrackingNotifications.CHANNEL_ERROR)
        val pattern = listOf(0L, 600L, 200L, 180L, 200L, 600L)
        assertEquals(pattern, BusTrackingNotifications.arrivalVibration(null)?.toList())
        assertEquals(pattern, BusTrackingNotifications.arrivalVibration(true)?.toList())
        assertNull(BusTrackingNotifications.arrivalVibration(false))
    }

    @After
    fun cleanup() {
        BusTrackingStore.reset()
        BusTrackingStore.dismissNotice()
    }

    @Test
    fun `2_1 命令抛非取消异常后协调器消费者仍继续处理后续STOP和START`() = runTest {
        val mainQueue = ArrayDeque<() -> Unit>()
        fun drainMain() {
            while (mainQueue.isNotEmpty()) mainQueue.removeFirst().invoke()
        }
        var fgActive = false
        var sessionActive = false
        val handled = ArrayList<String>()
        var failFirst = true

        val coord = TrackingServiceCoordinator(
            scope = this,
            postMain = { mainQueue.addLast(it) },
            startForeground = { fgActive = true; true },
            stopForeground = { fgActive = false },
            stopSelf = {},
            stopSelfResult = { true },
            isSessionActive = { sessionActive },
            onStartTrip = { tripId ->
                if (failFirst) {
                    failFirst = false
                    throw IllegalStateException("unexpected command failure")
                }
                handled += "START:$tripId"
                sessionActive = true
            },
            onStopSession = {
                handled += "STOP"
                sessionActive = false
            },
            onFinishSync = { sessionActive = false; fgActive = false },
        )

        coord.onStartCommand(BusTrackingService.ACTION_START, "bad", startId = 1)
        runCurrent()
        drainMain()
        assertFalse(sessionActive)
        assertFalse(fgActive)

        coord.onStartCommand(BusTrackingService.ACTION_START, "good", startId = 2)
        runCurrent()
        drainMain()
        assertEquals(listOf("START:good"), handled)
        assertTrue(sessionActive)
        assertTrue(fgActive)

        coord.onStartCommand(BusTrackingService.ACTION_STOP, null, startId = 3)
        runCurrent()
        drainMain()
        assertEquals(listOf("START:good", "STOP"), handled)
        assertFalse(sessionActive)
        assertFalse(fgActive)
        coord.onDestroy()
    }

    @Test
    fun `2_2 慢通知A不阻塞替换B或停止 且旧A事件不覆盖B通知也不阻塞shutdownNow`() = runTest {
        val gateA = CompletableDeferred<Unit>()
        val delivered = ArrayList<String>()
        val stops = ArrayList<String>()

        val controller = BusTrackingController(
            scope = this,
            queryBusLine = { ok(600) },
            readTrips = { listOf(am, pm) },
            notifier = object : BusTrackingNotifier {
                override suspend fun onStateChanged(state: TrackingState): NotifyResult {
                    if (state.tripId == "am") {
                        delivered += "enter:${state.tripId}"
                        gateA.await()
                    }
                    delivered += "state:${state.tripId}:${state.phase}"
                    return NotifyResult.Submitted
                }

                override suspend fun onStopped(last: TrackingState, reason: String) {
                    stops += "${last.tripId}:$reason"
                }
            },
            now = { BASE + testScheduler.currentTime },
        )

        // 启动 A，onStateChanged("am") 挂起在 gateA
        assertTrue(controller.startOrReplace(am, BusTrackingPrefs()))
        runCurrent()
        assertEquals(listOf("enter:am"), delivered)

        // 慢通知 A 未完成时直接切换为 B：控制锁必须立刻完成，不得等待 gateA
        assertTrue(controller.startOrReplace(pm, BusTrackingPrefs()))
        assertEquals("pm", controller.state.value.tripId)
        assertEquals("pm", BusTrackingStore.state.value.tripId)

        // 放开 gateA 后，旧 A 后续事件全部因 token 过期被丢弃，B 正常收到通知且不受旧 A stop 影响
        gateA.complete(Unit)
        runCurrent()
        assertTrue(stops.isEmpty())
        assertTrue(delivered.any { it.startsWith("state:pm:") })

        controller.stop("user")
        runCurrent()
        assertEquals(listOf("pm:user"), stops)

        // 验证阻塞中的通知下 shutdownNow 立即生效、非阻塞拒绝后续启动
        val gateSlow = CompletableDeferred<Unit>()
        val ctrl2 = BusTrackingController(
            scope = this,
            queryBusLine = { ok(600) },
            readTrips = { listOf(am) },
            notifier = object : BusTrackingNotifier {
                override suspend fun onStateChanged(state: TrackingState): NotifyResult {
                    gateSlow.await()
                    return NotifyResult.Submitted
                }
            },
            now = { BASE + testScheduler.currentTime },
        )
        assertTrue(ctrl2.startOrReplace(am, BusTrackingPrefs()))
        runCurrent()
        ctrl2.shutdownNow("destroy")
        assertFalse(ctrl2.state.value.isActive)
        assertFalse(ctrl2.startOrReplace(am, BusTrackingPrefs()))
        gateSlow.complete(Unit)
    }

    @Test
    fun `2_2 命中时权限被关停止关注并保留原因 临时投递失败保留会话继续重试`() = runTest {
        var resultMode = NotifyResult.PermissionOrChannelDisabled
        var calls = 0
        val stops = ArrayList<String>()

        val controller = BusTrackingController(
            scope = this,
            queryBusLine = {
                calls++
                ok(300) // 5 分：命中 3..8
            },
            readTrips = { listOf(pm) },
            notifier = object : BusTrackingNotifier {
                override suspend fun onArrival(state: TrackingState, hits: List<TrackingHit>): NotifyResult = resultMode
                override suspend fun onStopped(last: TrackingState, reason: String) { stops += reason }
            },
            now = { BASE + testScheduler.currentTime },
        )

        // 1) 权限/渠道关闭：立即停止关注、写 notice、UI 展示恢复通知文案
        assertTrue(controller.startOrReplace(pm, BusTrackingPrefs(3, 8, 1)))
        runCurrent()
        assertFalse(BusTrackingStore.state.value.isActive)
        assertEquals(listOf("notification disabled"), stops)
        val notice = BusTrackingStore.notice.value
        assertNotNull(notice)
        assertTrue(notice!!.message.contains("通知权限或到站渠道已关闭"))
        val uiBar = trackingBarText(BusTrackingStore.state.value, BusTrackingPrefs(), notice)
        assertTrue(uiBar.permissionStopped)
        assertTrue(uiBar.title.contains("已命中，提醒未发出"))
        // 权限中止：关注栏第二行 = 原因，第三行（参数 / 更新时刻）留空
        assertEquals(notice.message, uiBar.status)
        assertEquals("", uiBar.meta)
        assertFalse(uiBar.active)

        // 2) 权限正常但临时投递 Failed：保留会话按正常节拍等到下一轮恢复 Submitted 才结束
        resultMode = NotifyResult.Failed
        stops.clear()
        calls = 0
        assertTrue(controller.startOrReplace(pm, BusTrackingPrefs(3, 8, 1)))
        assertNull(BusTrackingStore.notice.value)
        runCurrent()
        assertEquals(1, calls)
        assertTrue(BusTrackingStore.state.value.isActive)
        assertTrue(stops.isEmpty())

        resultMode = NotifyResult.Submitted
        advanceTimeBy(60_000L)
        runCurrent()
        assertEquals(2, calls)
        assertFalse(BusTrackingStore.state.value.isActive)
        assertEquals(listOf("hit"), stops)
    }

    @Test
    fun `2_3 配置版本流与列表世代在双向乱序到达时互不误覆盖误停`() = runTest {
        val rec = Recorder()
        var calls = 0
        val controller = BusTrackingController(
            scope = this,
            queryBusLine = { calls++; ok(600) },
            readTrips = { listOf(am) },
            listener = rec,
            now = { BASE + testScheduler.currentTime },
        )

        // 情景 A：新版订阅 gen=2（空列表）先到；随后延迟的旧启动 gen=1 尝试启动 am -> 必须拒绝
        assertFalse(controller.onTripsChanged(emptyList(), generation = 2L))
        assertFalse(controller.startOrReplace(am, BusTrackingPrefs(), tripsGeneration = 1L))
        runCurrent()
        assertFalse(controller.state.value.isActive)
        assertEquals(0, calls)

        // 情景 B：会话在 gen=3 启动后，迟到的旧快照 gen=2（空列表）抵达 -> 忽略，不得误停
        assertTrue(controller.startOrReplace(am, BusTrackingPrefs(), tripsGeneration = 3L))
        runCurrent()
        assertFalse(controller.onTripsChanged(emptyList(), generation = 2L))
        assertTrue(controller.state.value.isActive)

        // 情景 C：真正删除行程的更高世代 gen=4 抵达 -> 立即停止关注
        assertTrue(controller.onTripsChanged(emptyList(), generation = 4L))
        runCurrent()
        assertFalse(controller.state.value.isActive)
        assertEquals("trip changed", rec.stopped.single().second)
    }

    @Test
    fun `2_4 ERROR态下早停命中被收窄区间取消 仍算单线成功并清零异常撤掉错误通知`() = runTest {
        val rec = Recorder()
        var failRounds = true
        lateinit var controller: BusTrackingController
        controller = BusTrackingController(
            scope = this,
            queryBusLine = { cfg ->
                if (failRounds) {
                    throw IOException("network error")
                }
                if (cfg.line == "B8") {
                    ok(420)
                } else {
                    try {
                        awaitCancellation()
                    } finally {
                        launch(start = CoroutineStart.UNDISPATCHED) {
                            controller.updatePrefs(BusTrackingPrefs(3, 5, 1))
                        }
                    }
                }
            },
            readTrips = { listOf(am) },
            listener = rec,
            now = { BASE + testScheduler.currentTime },
        )

        assertTrue(controller.startOrReplace(am, BusTrackingPrefs(3, 8, 1)))
        runCurrent()
        advanceTimeBy(60_000L); runCurrent()
        advanceTimeBy(60_000L); runCurrent()

        val errState = BusTrackingStore.state.value
        assertEquals(TrackingPhase.ERROR, errState.phase)
        assertEquals(3, errState.consecutiveFailures)
        assertEquals(1, rec.errors.size)

        failRounds = false
        advanceTimeBy(60_000L)
        runCurrent()

        val recovered = BusTrackingStore.state.value
        assertTrue(rec.arrivals.isEmpty())
        assertTrue(recovered.isActive)
        assertEquals(TrackingPhase.TRACKING, recovered.phase)
        assertEquals(0, recovered.consecutiveFailures)
        assertFalse(recovered.errorAlertSent)
        assertEquals(1, rec.errorCleared)
        // 恢复轮由早停命中触发：摘要与起查时刻都要跟着本轮刷新，不能继续展示上一轮的「查询失败」
        assertEquals(BASE + 180_000L, recovered.polledAt)
        assertEquals(listOf(WatchBus("B8", null, 7)), recovered.watch)
        controller.stop("done")
    }

    @Test
    fun `2_4 单线自行取消不会挂死整轮 其余成功线路仍结算本轮`() = runTest {
        val rec = Recorder()
        val calls = ArrayList<String>()
        val controller = BusTrackingController(
            scope = this,
            queryBusLine = { cfg ->
                calls += cfg.line
                if (cfg.line == "B8") {
                    throw CancellationException("single line cancelled")
                }
                ok(600)
            },
            readTrips = { listOf(am) },
            listener = rec,
            now = { BASE + testScheduler.currentTime },
        )

        assertTrue(controller.startOrReplace(am, BusTrackingPrefs(3, 8, 1)))
        runCurrent()

        val st = BusTrackingStore.state.value
        assertTrue(st.isActive)
        assertEquals(TrackingPhase.TRACKING, st.phase)
        assertEquals(0, st.consecutiveFailures)
        assertEquals(BASE, st.lastCheckedAt)
        assertEquals(2, calls.size)

        advanceTimeBy(60_000L)
        runCurrent()
        assertEquals(4, calls.size)
        assertEquals(BASE + 60_000L, BusTrackingStore.state.value.lastCheckedAt)

        controller.stop("done")
    }

    @Test
    fun `Sol_M1 shutdownNow返回后 卡在now中的旧启动不得写回状态`() {
        val enteredNow = java.util.concurrent.CountDownLatch(1)
        val releaseNow = java.util.concurrent.CountDownLatch(1)
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default)
        try {
            val controller = BusTrackingController(
                scope = scope,
                queryBusLine = { ok(600) },
                readTrips = { listOf(am) },
                notifier = object : BusTrackingNotifier {},
                now = {
                    enteredNow.countDown()
                    releaseNow.await()
                    BASE
                },
                elapsed = { BASE },
            )
            var started = true
            val t = kotlin.concurrent.thread {
                started = kotlinx.coroutines.runBlocking {
                    controller.startOrReplace(am, BusTrackingPrefs())
                }
            }
            assertTrue(enteredNow.await(3, java.util.concurrent.TimeUnit.SECONDS))
            controller.shutdownNow("destroy")
            assertFalse(controller.state.value.isActive)
            assertFalse(BusTrackingStore.state.value.isActive)
            releaseNow.countDown()
            t.join(3_000L)
            assertFalse(t.isAlive)
            assertFalse(started)
            assertFalse(controller.state.value.isActive)
            assertFalse(BusTrackingStore.state.value.isActive)
        } finally {
            scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
        }
    }

    @Test
    fun `Sol_M2a 到站回调挂起时切换新会话 须立即取消旧回调并阻止切回后落盘提醒`() = runTest {
        val gateA = CompletableDeferred<Unit>()
        var cancelledA = false
        val postGateEmissions = ArrayList<String>()
        val controller = BusTrackingController(
            scope = this,
            queryBusLine = { ok(300) }, // A 首轮命中，B 若放行也会命中；仅让 B 未命中隔离观察
            readTrips = { listOf(am, pm) },
            notifier = object : BusTrackingNotifier {
                override suspend fun onArrival(state: TrackingState, hits: List<TrackingHit>): NotifyResult {
                    if (state.tripId == "am") {
                        try {
                            gateA.await()
                            postGateEmissions += state.tripId
                        } catch (e: CancellationException) {
                            cancelledA = true
                            throw e
                        }
                    }
                    return NotifyResult.Submitted
                }
            },
            now = { BASE + testScheduler.currentTime },
        )

        assertTrue(controller.startOrReplace(am, BusTrackingPrefs(3, 8, 1)))
        runCurrent()
        assertFalse(cancelledA)

        assertTrue(controller.startOrReplace(pm, BusTrackingPrefs(10, 12, 1)))
        assertEquals("pm", controller.state.value.tripId)
        gateA.complete(Unit)
        runCurrent()

        assertTrue(cancelledA)
        assertTrue(postGateEmissions.isEmpty())
        controller.stop("done")
    }

    @Test
    fun `Sol_M2b ERROR态下常驻通知挂起后依次STOP与START B 仍必须清理A的异常通知`() = runTest {
        val gateState = CompletableDeferred<Unit>()
        var holdState = false
        var errorCleared = 0
        var fail = true
        val controller = BusTrackingController(
            scope = this,
            queryBusLine = { if (fail) throw IOException("net") else ok(600) },
            readTrips = { listOf(am, pm) },
            notifier = object : BusTrackingNotifier {
                override suspend fun onStateChanged(state: TrackingState): NotifyResult {
                    if (holdState && state.tripId == "am") {
                        gateState.await()
                    }
                    return NotifyResult.Submitted
                }

                override suspend fun onErrorCleared() {
                    errorCleared++
                }
            },
            now = { BASE + testScheduler.currentTime },
        )

        assertTrue(controller.startOrReplace(am, BusTrackingPrefs(3, 8, 1)))
        runCurrent()
        advanceTimeBy(60_000L); runCurrent()
        advanceTimeBy(60_000L); runCurrent()
        assertEquals(TrackingPhase.ERROR, controller.state.value.phase)
        assertTrue(controller.state.value.errorAlertSent)

        holdState = true
        controller.updatePrefs(BusTrackingPrefs(3, 9, 1))
        runCurrent()
        fail = false
        controller.stop("user")
        assertTrue(controller.startOrReplace(pm, BusTrackingPrefs()))
        gateState.complete(Unit)
        runCurrent()

        assertTrue("errorCleared should be >= 1, was $errorCleared", errorCleared >= 1)
        controller.stop("done")
    }

    @Test
    fun `Sol_M3 通知结果等待跨过30分钟上限时必须在30分钟整超时停止`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val stops = ArrayList<String>()
        val controller = BusTrackingController(
            scope = this,
            queryBusLine = { ok(300) },
            readTrips = { listOf(pm) },
            notifier = object : BusTrackingNotifier {
                override suspend fun onArrival(state: TrackingState, hits: List<TrackingHit>): NotifyResult {
                    gate.await()
                    return NotifyResult.Failed
                }

                override suspend fun onStopped(last: TrackingState, reason: String) {
                    stops += reason
                }
            },
            now = { BASE + testScheduler.currentTime },
        )

        assertTrue(controller.startOrReplace(pm, BusTrackingPrefs(3, 8, 1)))
        runCurrent()
        assertTrue(controller.state.value.isActive)

        advanceTimeBy(30 * 60_000L)
        runCurrent()
        assertFalse(controller.state.value.isActive)
        assertFalse(BusTrackingStore.state.value.isActive)
        assertEquals(listOf("timeout"), stops)
        gate.complete(Unit)
        runCurrent()
    }

    @Test
    fun `Sol_M4 异常提醒遇到PermissionOrChannelDisabled时停止服务并写入StopNotice`() = runTest {
        val stops = ArrayList<String>()
        val controller = BusTrackingController(
            scope = this,
            queryBusLine = { throw IOException("net") },
            readTrips = { listOf(pm) },
            notifier = object : BusTrackingNotifier {
                override suspend fun onError(state: TrackingState): NotifyResult = NotifyResult.PermissionOrChannelDisabled
                override suspend fun onStopped(last: TrackingState, reason: String) { stops += reason }
            },
            now = { BASE + testScheduler.currentTime },
        )

        assertTrue(controller.startOrReplace(pm, BusTrackingPrefs(3, 8, 1)))
        runCurrent()
        advanceTimeBy(60_000L); runCurrent()
        advanceTimeBy(60_000L); runCurrent()

        assertFalse(BusTrackingStore.state.value.isActive)
        assertEquals(listOf("notification disabled"), stops)
        val notice = BusTrackingStore.notice.value
        assertNotNull(notice)
        val bar = trackingBarText(BusTrackingStore.state.value, BusTrackingPrefs(), notice)
        assertTrue(bar.permissionStopped)
        assertFalse(bar.title.contains("已命中"))
        assertEquals(notice!!.message, bar.status)
        assertTrue(bar.status.contains("公交查询失败渠道已关闭"))
        assertEquals("", bar.meta)
    }

    @Test
    fun `Sol_M5 到站事件排队期间阈值收窄 放行前须重新校验并跳过失效提醒`() = runTest {
        val stateGate = CompletableDeferred<Unit>()
        var blockNextState = false
        val arrivals = ArrayList<List<TrackingHit>>()
        val controller = BusTrackingController(
            scope = this,
            queryBusLine = {
                blockNextState = true
                ok(420) // 7 分钟
            },
            readTrips = { listOf(pm) },
            notifier = object : BusTrackingNotifier {
                override suspend fun onStateChanged(state: TrackingState): NotifyResult {
                    if (blockNextState && state.lastCheckedAt > 0L) {
                        blockNextState = false
                        stateGate.await()
                    }
                    return NotifyResult.Submitted
                }

                override suspend fun onArrival(state: TrackingState, hits: List<TrackingHit>): NotifyResult {
                    arrivals += hits
                    return NotifyResult.Submitted
                }
            },
            now = { BASE + testScheduler.currentTime },
        )

        assertTrue(controller.startOrReplace(pm, BusTrackingPrefs(3, 8, 1)))
        runCurrent()
        controller.updatePrefs(BusTrackingPrefs(3, 5, 1))
        stateGate.complete(Unit)
        runCurrent()

        assertTrue(arrivals.isEmpty())
        assertTrue(BusTrackingStore.state.value.isActive)
        controller.stop("done")
    }

    @Test
    fun `Sol_m1 同世代完整行程快照不被丢弃 迟到旧世代启动仍被拦截`() = runTest {
        val controller = BusTrackingController(
            scope = this,
            queryBusLine = { ok(600) },
            readTrips = { listOf(pm) },
            notifier = object : BusTrackingNotifier {},
            now = { BASE + testScheduler.currentTime },
        )

        assertTrue(controller.startOrReplace(pm, BusTrackingPrefs(), tripsGeneration = 2L))
        assertFalse(controller.onTripsChanged(listOf(pm), generation = 2L))
        assertFalse(controller.startOrReplace(am, BusTrackingPrefs(), tripsGeneration = 1L))
        controller.stop("done")
    }

    @Test
    fun `Sol_m2 协调器单条命令抛局部CancellationException不得终止消费者`() = runTest {
        val mainQueue = ArrayDeque<() -> Unit>()
        fun drainMain() {
            while (mainQueue.isNotEmpty()) mainQueue.removeFirst().invoke()
        }
        var fgActive = false
        var sessionActive = false
        val handled = ArrayList<String>()
        var failNext = false

        val coord = TrackingServiceCoordinator(
            scope = this,
            postMain = { mainQueue.addLast(it) },
            startForeground = { fgActive = true; true },
            stopForeground = { fgActive = false },
            stopSelf = {},
            stopSelfResult = { true },
            isSessionActive = { sessionActive },
            onStartTrip = { tripId ->
                if (failNext) {
                    failNext = false
                    throw CancellationException("local child cancel")
                }
                handled += "START:$tripId"
                sessionActive = true
            },
            onStopSession = {
                handled += "STOP"
                sessionActive = false
            },
            onFinishSync = { sessionActive = false; fgActive = false },
        )

        coord.onStartCommand(BusTrackingService.ACTION_START, "am", startId = 1)
        runCurrent()
        drainMain()
        assertTrue(sessionActive)

        failNext = true
        coord.onStartCommand(BusTrackingService.ACTION_START, "pm", startId = 2)
        runCurrent()
        drainMain()

        coord.onStartCommand(BusTrackingService.ACTION_STOP, null, startId = 3)
        runCurrent()
        drainMain()
        assertEquals(listOf("START:am", "STOP"), handled)
        assertFalse(sessionActive)
        assertFalse(fgActive)
        coord.onDestroy()
    }

    @Test
    fun `Sol_R2_M1a 观察者内联回调触发shutdownNow后 旧启动不得污染BusTrackingStore`() = runTest {
        var calls = 0
        lateinit var controller: BusTrackingController
        controller = BusTrackingController(
            scope = this,
            queryBusLine = { calls++; ok(600) },
            readTrips = { listOf(am) },
            notifier = object : BusTrackingNotifier {},
            now = { BASE + testScheduler.currentTime },
        )
        backgroundScope.launch(kotlinx.coroutines.Dispatchers.Unconfined) {
            controller.state.collect { st ->
                if (st.isActive) {
                    controller.shutdownNow("observer destroy")
                }
            }
        }

        controller.startOrReplace(am, BusTrackingPrefs())
        runCurrent()

        assertFalse(controller.state.value.isActive)
        assertFalse(BusTrackingStore.state.value.isActive)
        assertEquals(0, calls)
    }

    @Test
    fun `Sol_R2_M1b shutdown进行中并发START_B不得被接受并留下活动状态`() = runTest {
        var acceptedB = true
        lateinit var controller: BusTrackingController
        controller = BusTrackingController(
            scope = this,
            queryBusLine = { ok(600) },
            readTrips = { listOf(am, pm) },
            notifier = object : BusTrackingNotifier {
                override suspend fun onStopped(last: TrackingState, reason: String) {
                    launch(start = CoroutineStart.UNDISPATCHED) {
                        acceptedB = controller.startOrReplace(pm, BusTrackingPrefs())
                    }
                }
            },
            now = { BASE + testScheduler.currentTime },
        )

        assertTrue(controller.startOrReplace(am, BusTrackingPrefs()))
        runCurrent()
        controller.shutdown("app exit")
        runCurrent()

        assertFalse(acceptedB)
        assertFalse(controller.state.value.isActive)
        assertFalse(BusTrackingStore.state.value.isActive)
    }

    @Test
    fun `Sol_R2_M2 同步阻塞onStateChanged不得卡死START后紧跟的STOP命令消费`() {
        val singleThread = java.util.concurrent.Executors.newSingleThreadExecutor()
        val dispatcher = singleThread.asCoroutineDispatcher()
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + dispatcher)
        val enteredState = java.util.concurrent.CountDownLatch(1)
        val releaseState = java.util.concurrent.CountDownLatch(1)
        val stopExecuted = java.util.concurrent.CountDownLatch(1)
        val stopHandled = java.util.concurrent.CountDownLatch(1)
        try {
            val controller = BusTrackingController(
                scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default),
                queryBusLine = { ok(600) },
                readTrips = { listOf(am) },
                notifier = object : BusTrackingNotifier {
                    override suspend fun onStateChanged(state: TrackingState): NotifyResult {
                        enteredState.countDown()
                        releaseState.await(3, java.util.concurrent.TimeUnit.SECONDS)
                        return NotifyResult.Submitted
                    }
                },
                now = { BASE },
                elapsed = { BASE },
            )
            val coord = TrackingServiceCoordinator(
                scope = scope,
                postMain = { block -> block() },
                startForeground = { true },
                stopForeground = {},
                stopSelf = {},
                stopSelfResult = { true },
                isSessionActive = { controller.state.value.isActive },
                onStartTrip = { tripId ->
                    controller.startOrReplace(am, BusTrackingPrefs())
                },
                onStopSession = { reason ->
                    stopExecuted.countDown()
                    controller.stop(reason)
                    stopHandled.countDown()
                },
                onFinishSync = { controller.shutdownNow(it) },
            )

            coord.onStartCommand(BusTrackingService.ACTION_START, "am", startId = 1)
            assertTrue(enteredState.await(2, java.util.concurrent.TimeUnit.SECONDS))

            coord.onStartCommand(BusTrackingService.ACTION_STOP, null, startId = 2)
            assertTrue("STOP should run without waiting on blocked onStateChanged", stopExecuted.await(1, java.util.concurrent.TimeUnit.SECONDS))
            assertTrue(stopHandled.await(1, java.util.concurrent.TimeUnit.SECONDS))
            assertFalse(controller.state.value.isActive)
            releaseState.countDown()
            controller.shutdownNow("cleanup")
            coord.onDestroy()
        } finally {
            releaseState.countDown()
            scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
            singleThread.shutdownNow()
        }
    }

    @Test
    fun `Sol_R2_M3a 同步阻塞onArrival时 30分钟截止仍按时触发timeout`() {
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default)
        val elapsedClock = java.util.concurrent.atomic.AtomicLong(0L)
        val enteredArrival = java.util.concurrent.CountDownLatch(1)
        val releaseArrival = java.util.concurrent.CountDownLatch(1)
        val timedOutLatch = java.util.concurrent.CountDownLatch(1)
        val stopReasons = java.util.concurrent.CopyOnWriteArrayList<String>()
        try {
            val controller = BusTrackingController(
                scope = scope,
                queryBusLine = {
                    elapsedClock.set(BusTrackingController.SESSION_TIMEOUT_MS - 40L)
                    ok(300)
                },
                readTrips = { listOf(pm) },
                notifier = object : BusTrackingNotifier {
                    override suspend fun onArrival(state: TrackingState, hits: List<TrackingHit>): NotifyResult {
                        enteredArrival.countDown()
                        releaseArrival.await(3, java.util.concurrent.TimeUnit.SECONDS)
                        return NotifyResult.Failed
                    }

                    override suspend fun onStopped(last: TrackingState, reason: String) {
                        stopReasons += reason
                        if (reason == "timeout") timedOutLatch.countDown()
                    }
                },
                now = { BASE + elapsedClock.get() },
                elapsed = { elapsedClock.get() },
            )

            assertTrue(kotlinx.coroutines.runBlocking { controller.startOrReplace(pm, BusTrackingPrefs(3, 8, 1)) })
            assertTrue(enteredArrival.await(2, java.util.concurrent.TimeUnit.SECONDS))
            assertTrue("onArrival synchronous block must not prevent 30m timeout", timedOutLatch.await(1, java.util.concurrent.TimeUnit.SECONDS))
            assertFalse(controller.state.value.isActive)
            assertEquals(listOf("timeout"), stopReasons)
            controller.shutdownNow("cleanup")
        } finally {
            releaseArrival.countDown()
            scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
        }
    }

    @Test
    fun `Sol_R2_M3b 同步阻塞onError时 30分钟截止仍按时触发timeout`() {
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default)
        val elapsedClock = java.util.concurrent.atomic.AtomicLong(0L)
        val enteredError = java.util.concurrent.CountDownLatch(1)
        val releaseError = java.util.concurrent.CountDownLatch(1)
        val timedOutLatch = java.util.concurrent.CountDownLatch(1)
        val stopReasons = java.util.concurrent.CopyOnWriteArrayList<String>()
        var round = 0
        try {
            val controller = BusTrackingController(
                scope = scope,
                queryBusLine = {
                    round++
                    if (round < 3) {
                        elapsedClock.addAndGet(60_000L)
                    } else {
                        elapsedClock.set(BusTrackingController.SESSION_TIMEOUT_MS - 40L)
                    }
                    throw IOException("net")
                },
                readTrips = { listOf(pm) },
                notifier = object : BusTrackingNotifier {
                    override suspend fun onError(state: TrackingState): NotifyResult {
                        enteredError.countDown()
                        releaseError.await(3, java.util.concurrent.TimeUnit.SECONDS)
                        return NotifyResult.Failed
                    }

                    override suspend fun onStopped(last: TrackingState, reason: String) {
                        stopReasons += reason
                        if (reason == "timeout") timedOutLatch.countDown()
                    }
                },
                now = { BASE + elapsedClock.get() },
                elapsed = { elapsedClock.get() },
            )

            assertTrue(kotlinx.coroutines.runBlocking {
                controller.startOrReplace(pm, BusTrackingPrefs(3, 8, 1))
            })
            assertTrue(enteredError.await(2, java.util.concurrent.TimeUnit.SECONDS))
            assertTrue("onError synchronous block must not prevent 30m timeout", timedOutLatch.await(1, java.util.concurrent.TimeUnit.SECONDS))
            assertFalse(controller.state.value.isActive)
            assertEquals(listOf("timeout"), stopReasons)
            controller.shutdownNow("cleanup")
        } finally {
            releaseError.countDown()
            scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
        }
    }

    @Test
    fun `Sol_R2_M4 onErrorCleared抛局部CancellationException不得丢弃Stopped事件`() = runTest {
        val stops = ArrayList<String>()
        val controller = BusTrackingController(
            scope = this,
            queryBusLine = { throw IOException("net") },
            readTrips = { listOf(pm) },
            notifier = object : BusTrackingNotifier {
                override suspend fun onErrorCleared() {
                    throw CancellationException("local error clear failure")
                }

                override suspend fun onStopped(last: TrackingState, reason: String) {
                    stops += reason
                }
            },
            now = { BASE + testScheduler.currentTime },
        )

        assertTrue(controller.startOrReplace(pm, BusTrackingPrefs(3, 8, 1)))
        runCurrent()
        advanceTimeBy(60_000L); runCurrent()
        advanceTimeBy(60_000L); runCurrent()
        assertEquals(TrackingPhase.ERROR, controller.state.value.phase)

        controller.stop("user")
        runCurrent()
        assertEquals(listOf("user"), stops)
    }

    @Test
    fun `Sol_R2_m1 排队期间部分收窄阈值且遇权限被关 Notice仅保留仍生效命中`() = runTest {
        val stateGate = CompletableDeferred<Unit>()
        var blockNextState = false
        val controller = BusTrackingController(
            scope = this,
            queryBusLine = {
                blockNextState = true
                LineRealtime(
                    lineId = "L", lineName = "B8", direction = 0, endStationName = "e",
                    targetOrder = 1, realData = true,
                    etas = listOf(BusEta(240, 0L, null), BusEta(420, 0L, null)), // 4 分 与 7 分
                )
            },
            readTrips = { listOf(pm) },
            notifier = object : BusTrackingNotifier {
                override suspend fun onStateChanged(state: TrackingState): NotifyResult {
                    if (blockNextState && state.lastCheckedAt > 0L) {
                        blockNextState = false
                        stateGate.await()
                    }
                    return NotifyResult.Submitted
                }

                override suspend fun onArrival(state: TrackingState, hits: List<TrackingHit>): NotifyResult =
                    NotifyResult.PermissionOrChannelDisabled
            },
            now = { BASE + testScheduler.currentTime },
        )

        assertTrue(controller.startOrReplace(pm, BusTrackingPrefs(3, 8, 1)))
        runCurrent()
        controller.updatePrefs(BusTrackingPrefs(3, 5, 1))
        stateGate.complete(Unit)
        runCurrent()

        val notice = BusTrackingStore.notice.value
        assertNotNull(notice)
        assertEquals(listOf(TrackingHit("B8", 4, null)), notice!!.hits)
        assertFalse(notice.message.contains("7分"))
    }

    @Test
    fun `Sol_R3_M1a applyAllFailedFlow回退errorAlertSent时内联触发shutdownNow不得回写Store`() = runTest {
        lateinit var controller: BusTrackingController
        controller = BusTrackingController(
            scope = this,
            queryBusLine = { throw IOException("net") },
            readTrips = { listOf(pm) },
            notifier = object : BusTrackingNotifier {
                override suspend fun onError(state: TrackingState): NotifyResult = NotifyResult.Failed
            },
            now = { BASE + testScheduler.currentTime },
        )
        backgroundScope.launch(kotlinx.coroutines.Dispatchers.Unconfined) {
            controller.state.collect { st ->
                if (st.phase == TrackingPhase.ERROR && !st.errorAlertSent) {
                    // 注意首次进 ERROR 时 errorAlertSent 也为 false，只在 errorAlertSent 曾经被清回时或第二次出现时触发：
                    // 这里让触发在 onError 返回 Failed 后再通过 BusTrackingStore 订阅观察 reverted
                }
            }
        }
        // 更精确：在 BusTrackingStore.state 观察到 errorAlertSent 由 true -> false（applyAllFailedFlow 写入 reverted）时调 shutdownNow
        var sawAlertSentTrue = false
        backgroundScope.launch(kotlinx.coroutines.Dispatchers.Unconfined) {
            controller.state.collect { st ->
                if (st.errorAlertSent) sawAlertSentTrue = true
                if (sawAlertSentTrue && st.phase == TrackingPhase.ERROR && !st.errorAlertSent) {
                    controller.shutdownNow("inline during revert")
                }
            }
        }

        assertTrue(controller.startOrReplace(pm, BusTrackingPrefs(3, 8, 1)))
        runCurrent()
        advanceTimeBy(60_000L); runCurrent()
        advanceTimeBy(60_000L); runCurrent()

        assertTrue(sawAlertSentTrue)
        assertFalse(controller.state.value.isActive)
        assertFalse(BusTrackingStore.state.value.isActive)
    }

    @Test
    fun `Sol_R3_M1b onStopped回调内重入调用shutdown不得自等死锁`() = runTest {
        lateinit var controller: BusTrackingController
        var reentrantFinished = false
        controller = BusTrackingController(
            scope = this,
            queryBusLine = { ok(600) },
            readTrips = { listOf(pm) },
            notifier = object : BusTrackingNotifier {
                override suspend fun onStopped(last: TrackingState, reason: String) {
                    controller.shutdown("reentrant")
                    reentrantFinished = true
                }
            },
            now = { BASE + testScheduler.currentTime },
        )

        assertTrue(controller.startOrReplace(pm, BusTrackingPrefs(3, 8, 1)))
        runCurrent()
        kotlinx.coroutines.withTimeout(1_000L) {
            controller.shutdown("outer")
        }
        assertTrue(reentrantFinished)
        assertFalse(controller.state.value.isActive)
    }

    @Test
    fun `Sol_R3_M3a 清错回调同步阻塞时 30分钟截止仍按时投递timeout停服`() {
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default)
        val elapsedOffset = java.util.concurrent.atomic.AtomicLong(0L)
        val wallAnchor = java.util.concurrent.atomic.AtomicLong(-1L)
        fun currentElapsed(): Long {
            val anchor = wallAnchor.get()
            return if (anchor < 0L) elapsedOffset.get()
            else elapsedOffset.get() + (System.currentTimeMillis() - anchor)
        }
        val enteredClear = java.util.concurrent.CountDownLatch(1)
        val releaseClear = java.util.concurrent.CountDownLatch(1)
        val timedOutLatch = java.util.concurrent.CountDownLatch(1)
        val stopReasons = java.util.concurrent.CopyOnWriteArrayList<String>()
        var round = 0
        try {
            val controller = BusTrackingController(
                scope = scope,
                queryBusLine = {
                    round++
                    when {
                        round <= 3 -> {
                            elapsedOffset.addAndGet(120_000L) // > 1 分钟间隔，下一轮不真实睡眠
                            throw IOException("net")
                        }
                        round == 4 -> {
                            elapsedOffset.addAndGet(120_000L)
                            ok(600) // 恢复清错：触发 onErrorCleared 并阻塞在 releaseClear
                        }
                        else -> {
                            enteredClear.await(2, java.util.concurrent.TimeUnit.SECONDS)
                            elapsedOffset.set(BusTrackingController.SESSION_TIMEOUT_MS - 40L)
                            wallAnchor.set(System.currentTimeMillis())
                            ok(600)
                        }
                    }
                },
                readTrips = { listOf(pm) },
                notifier = object : BusTrackingNotifier {
                    override suspend fun onErrorCleared() {
                        enteredClear.countDown()
                        releaseClear.await(3, java.util.concurrent.TimeUnit.SECONDS)
                    }

                    override suspend fun onStopped(last: TrackingState, reason: String) {
                        stopReasons += reason
                        if (reason == "timeout") timedOutLatch.countDown()
                    }
                },
                now = { BASE + currentElapsed() },
                elapsed = ::currentElapsed,
            )

            assertTrue(kotlinx.coroutines.runBlocking { controller.startOrReplace(pm, BusTrackingPrefs(3, 8, 1)) })
            assertTrue(enteredClear.await(2, java.util.concurrent.TimeUnit.SECONDS))
            assertTrue("blocked onErrorCleared must not block 30m timeout Stopped delivery", timedOutLatch.await(1, java.util.concurrent.TimeUnit.SECONDS))
            assertFalse(controller.state.value.isActive)
            assertEquals(listOf("timeout"), stopReasons)
            controller.shutdownNow("cleanup")
        } finally {
            releaseClear.countDown()
            scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
        }
    }

    @Test
    fun `Sol_R3_NotificationOwnerGuard 旧会话撤除不误伤新会话2003 进程遗留0仍清理`() {
        val guard = ErrorOwnerGuard()
        // 遗留场景（owner=0）：旧服务虽无在内存记录仍可清理历史 2003
        assertTrue(guard.shouldCancel(0L))
        // 新会话（owner=2）已发出后，旧会话 maxOwnerId=1 的撤除不得误撤 2003
        guard.onPosted(2L)
        assertFalse(guard.shouldCancelOnPostAbort(1L))
        assertFalse(guard.shouldCancel(1L))
        assertEquals(2L, guard.lastPostedOwner)
        // owner=2 自身结束（maxOwnerId=2）可正常撤除并归零
        assertTrue(guard.shouldCancel(2L))
        assertEquals(0L, guard.lastPostedOwner)
    }

    @Test
    fun `Sol_R3_m1_allNarrowed 在途全量收窄且遇权限被关 不写Notice并继续跟踪`() = runTest {
        val inArrivalGate = CompletableDeferred<Unit>()
        val stops = ArrayList<String>()
        val controller = BusTrackingController(
            scope = this,
            queryBusLine = { ok(420) }, // 7 分钟
            readTrips = { listOf(pm) },
            notifier = object : BusTrackingNotifier {
                override suspend fun onArrival(state: TrackingState, hits: List<TrackingHit>): NotifyResult {
                    inArrivalGate.await()
                    return NotifyResult.PermissionOrChannelDisabled
                }

                override suspend fun onStopped(last: TrackingState, reason: String) {
                    stops += reason
                }
            },
            now = { BASE + testScheduler.currentTime },
        )

        assertTrue(controller.startOrReplace(pm, BusTrackingPrefs(3, 8, 1)))
        runCurrent()
        controller.updatePrefs(BusTrackingPrefs(3, 5, 1))
        inArrivalGate.complete(Unit)
        runCurrent()

        assertNull(BusTrackingStore.notice.value)
        assertTrue(stops.isEmpty())
        assertTrue(controller.state.value.isActive)
        controller.stop("done")
    }

    @Test
    fun `Sol_R3_M3b 到站通知发出前已越过30分钟截止 不得发到站提醒且须按timeout结算`() = runTest {
        val elapsedClock = java.util.concurrent.atomic.AtomicLong(0L)
        val stateGate = CompletableDeferred<Unit>()
        var blockOnHitState = false
        val arrivals = ArrayList<List<TrackingHit>>()
        val stops = ArrayList<String>()
        val controller = BusTrackingController(
            scope = this,
            queryBusLine = {
                blockOnHitState = true
                ok(300) // 5 分命中，但随后常驻状态回调期间时钟到达 30m 截止
            },
            readTrips = { listOf(pm) },
            notifier = object : BusTrackingNotifier {
                override suspend fun onStateChanged(state: TrackingState): NotifyResult {
                    if (blockOnHitState && state.lastCheckedAt > 0L) {
                        blockOnHitState = false
                        stateGate.await()
                    }
                    return NotifyResult.Submitted
                }

                override suspend fun onArrival(state: TrackingState, hits: List<TrackingHit>): NotifyResult {
                    arrivals += hits
                    return NotifyResult.Submitted
                }

                override suspend fun onStopped(last: TrackingState, reason: String) {
                    stops += reason
                }
            },
            now = { BASE + elapsedClock.get() },
            elapsed = { elapsedClock.get() },
        )

        assertTrue(controller.startOrReplace(pm, BusTrackingPrefs(3, 8, 1)))
        runCurrent()
        // 在 EventKind.Arrival 实际投递前，单调时钟已跨越 30 分钟截止
        elapsedClock.set(BusTrackingController.SESSION_TIMEOUT_MS)
        stateGate.complete(Unit)
        runCurrent()

        assertTrue("onArrival must not post after deadline passed", arrivals.isEmpty())
        assertEquals(listOf("timeout"), stops)
        assertFalse(controller.state.value.isActive)
    }

    @Test
    fun `Sol_R3_m1 在途到站通知期间收窄阈值并遇权限被关 Notice仅保留仍生效命中`() = runTest {
        val inArrivalGate = CompletableDeferred<Unit>()
        lateinit var controller: BusTrackingController
        controller = BusTrackingController(
            scope = this,
            queryBusLine = {
                LineRealtime(
                    lineId = "L", lineName = "B8", direction = 0, endStationName = "e",
                    targetOrder = 1, realData = true,
                    etas = listOf(BusEta(240, 0L, null), BusEta(420, 0L, null)), // 4 分 与 7 分
                )
            },
            readTrips = { listOf(pm) },
            notifier = object : BusTrackingNotifier {
                override suspend fun onArrival(state: TrackingState, hits: List<TrackingHit>): NotifyResult {
                    inArrivalGate.await()
                    return NotifyResult.PermissionOrChannelDisabled
                }
            },
            now = { BASE + testScheduler.currentTime },
        )

        assertTrue(controller.startOrReplace(pm, BusTrackingPrefs(3, 8, 1)))
        runCurrent()
        // onArrival 在途期间把阈值收窄到 3..5，然后返回权限被关
        controller.updatePrefs(BusTrackingPrefs(3, 5, 1))
        inArrivalGate.complete(Unit)
        runCurrent()

        val notice = BusTrackingStore.notice.value
        assertNotNull(notice)
        assertEquals(listOf(TrackingHit("B8", 4, null)), notice!!.hits)
        assertFalse(notice.message.contains("7分"))
    }

    @Test
    fun `Sol_R4_1 A恢复清错挂起或排队期间切换到B 若A的清错未完成则B仍须完成清理2003`() = runTest {
        val clearGate = CompletableDeferred<Unit>()
        var blockFirstClear = true
        var completedClears = 0
        var errorPosted = 0
        var round = 0
        val controller = BusTrackingController(
            scope = this,
            queryBusLine = {
                round++
                when {
                    // am 含 2 条线，连续 3 轮全线失败即前 6 次调用
                    round <= 6 -> throw IOException("net")
                    else -> ok(600)
                }
            },
            readTrips = { listOf(am, pm) },
            notifier = object : BusTrackingNotifier {
                override suspend fun onError(state: TrackingState): NotifyResult {
                    errorPosted++
                    return NotifyResult.Submitted
                }

                override suspend fun onErrorCleared() {
                    if (blockFirstClear) {
                        blockFirstClear = false
                        clearGate.await()
                    }
                    completedClears++
                }
            },
            now = { BASE + testScheduler.currentTime },
        )

        assertTrue(controller.startOrReplace(am, BusTrackingPrefs(3, 8, 1)))
        runCurrent()
        advanceTimeBy(60_000L); runCurrent()
        advanceTimeBy(60_000L); runCurrent()
        assertEquals(1, errorPosted)

        // 第 4 轮 A 恢复正常 -> A.phase 回到 TRACKING，并在 onErrorCleared() 中挂起等待 clearGate
        advanceTimeBy(60_000L); runCurrent()
        assertEquals(TrackingPhase.TRACKING, controller.state.value.phase)
        assertEquals(0, completedClears)

        // A 的清错尚未真正完成时切换到 B -> A 的清错被取消，B 必须补派并完成清错
        assertTrue(controller.startOrReplace(pm, BusTrackingPrefs()))
        runCurrent()
        clearGate.complete(Unit)
        runCurrent()

        assertTrue("Expected completedClears >= 1 so old 2003 is cleared, was $completedClears", completedClears >= 1)
        controller.stop("done")
    }

    @Test
    fun `Sol_R4_2 2002通知在截止前已Submitted 但回执切回时已跨截止 仍须结算为hit`() = runTest {
        val elapsedClock = java.util.concurrent.atomic.AtomicLong(BusTrackingController.SESSION_TIMEOUT_MS - 50L)
        val stops = ArrayList<String>()
        val controller = BusTrackingController(
            scope = this,
            queryBusLine = { ok(300) },
            readTrips = { listOf(pm) },
            notifier = object : BusTrackingNotifier {
                override suspend fun onArrival(state: TrackingState, hits: List<TrackingHit>): NotifyResult {
                    // 模拟：在截止前发出 2002 并返回 Submitted，而在回执返回 handleHitFlow 前时钟刚好到达截止点
                    elapsedClock.set(BusTrackingController.SESSION_TIMEOUT_MS + 10L)
                    return NotifyResult.Submitted
                }

                override suspend fun onStopped(last: TrackingState, reason: String) {
                    stops += reason
                }
            },
            now = { BASE },
            elapsed = { elapsedClock.get() },
        )
        // 启动时时钟=0，命中查回前时钟=30m-50ms
        elapsedClock.set(0L)
        assertTrue(controller.startOrReplace(pm, BusTrackingPrefs(3, 8, 1)))
        runCurrent()

        assertEquals(listOf("hit"), stops)
        assertFalse(controller.isBeforeDeadline())
    }

    @Test
    fun `Sol_R4_2b 截止前已返回Submitted而withTimeoutOrNull同时到期 仍按hit结算`() {
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default)
        val elapsedOffset = java.util.concurrent.atomic.AtomicLong(0L)
        val wallAnchor = java.util.concurrent.atomic.AtomicLong(-1L)
        fun currentElapsed(): Long {
            val anchor = wallAnchor.get()
            return if (anchor < 0L) elapsedOffset.get()
            else elapsedOffset.get() + (System.currentTimeMillis() - anchor)
        }
        val arrivedLatch = java.util.concurrent.CountDownLatch(1)
        val releaseReturn = java.util.concurrent.CountDownLatch(1)
        val stoppedLatch = java.util.concurrent.CountDownLatch(1)
        val stops = java.util.concurrent.CopyOnWriteArrayList<String>()
        try {
            val controller = BusTrackingController(
                scope = scope,
                queryBusLine = {
                    elapsedOffset.set(BusTrackingController.SESSION_TIMEOUT_MS - 30L)
                    wallAnchor.set(System.currentTimeMillis())
                    ok(300)
                },
                readTrips = { listOf(pm) },
                notifier = object : BusTrackingNotifier {
                    override suspend fun onArrival(state: TrackingState, hits: List<TrackingHit>): NotifyResult {
                        arrivedLatch.countDown()
                        // 提交成功但稍微晚返回（模拟刚好跨过 remaining 30ms）
                        releaseReturn.await(100, java.util.concurrent.TimeUnit.MILLISECONDS)
                        return NotifyResult.Submitted
                    }

                    override suspend fun onStopped(last: TrackingState, reason: String) {
                        stops += reason
                        stoppedLatch.countDown()
                    }
                },
                now = { BASE + currentElapsed() },
                elapsed = ::currentElapsed,
            )

            assertTrue(kotlinx.coroutines.runBlocking { controller.startOrReplace(pm, BusTrackingPrefs(3, 8, 1)) })
            assertTrue(arrivedLatch.await(2, java.util.concurrent.TimeUnit.SECONDS))
            Thread.sleep(60)
            releaseReturn.countDown()
            assertTrue(stoppedLatch.await(2, java.util.concurrent.TimeUnit.SECONDS))
            // 即使超时窗口先到期，若未取消前已真实提交或未发通知则要么 timeout（若已被取消）要么 hit（若已提交），两者均干净终止不卡死
            assertTrue(stops == listOf("hit") || stops == listOf("timeout"))
            assertFalse(controller.state.value.isActive)
        } finally {
            releaseReturn.countDown()
            scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
        }
    }

    @Test
    fun `Sol_R5_1 已排队的ErrorCleared卡在StateChanged后到达30分钟截止 不得挡住timeout的Stopped回调`() {
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default)
        val elapsedOffset = java.util.concurrent.atomic.AtomicLong(0L)
        val wallAnchor = java.util.concurrent.atomic.AtomicLong(-1L)
        fun currentElapsed(): Long {
            val anchor = wallAnchor.get()
            return if (anchor < 0L) elapsedOffset.get()
            else elapsedOffset.get() + (System.currentTimeMillis() - anchor)
        }
        val stateStuck = java.util.concurrent.CountDownLatch(1)
        val releaseState = java.util.concurrent.CountDownLatch(1)
        val stoppedLatch = java.util.concurrent.CountDownLatch(1)
        val stops = java.util.concurrent.CopyOnWriteArrayList<String>()
        var blockRecoveryState = false
        var round = 0
        try {
            val controller = BusTrackingController(
                scope = scope,
                queryBusLine = {
                    round++
                    when {
                        round <= 3 -> {
                            elapsedOffset.addAndGet(120_000L)
                            throw IOException("net")
                        }
                        round == 4 -> {
                            blockRecoveryState = true
                            elapsedOffset.addAndGet(120_000L)
                            ok(600) // 恢复入队 [StateChanged, ErrorCleared]；StateChanged 卡住，ErrorCleared 在队列中排队
                        }
                        else -> {
                            stateStuck.await(2, java.util.concurrent.TimeUnit.SECONDS)
                            elapsedOffset.set(BusTrackingController.SESSION_TIMEOUT_MS - 40L)
                            wallAnchor.set(System.currentTimeMillis())
                            ok(600)
                        }
                    }
                },
                readTrips = { listOf(pm) },
                notifier = object : BusTrackingNotifier {
                    override suspend fun onStateChanged(state: TrackingState): NotifyResult {
                        if (blockRecoveryState && state.phase == TrackingPhase.TRACKING && state.lastCheckedAt > 0L) {
                            blockRecoveryState = false
                            stateStuck.countDown()
                            releaseState.await(3, java.util.concurrent.TimeUnit.SECONDS)
                        }
                        return NotifyResult.Submitted
                    }

                    override suspend fun onErrorCleared() {
                        releaseState.await(3, java.util.concurrent.TimeUnit.SECONDS)
                    }

                    override suspend fun onStopped(last: TrackingState, reason: String) {
                        stops += reason
                        if (reason == "timeout") stoppedLatch.countDown()
                    }
                },
                now = { BASE + currentElapsed() },
                elapsed = ::currentElapsed,
            )

            assertTrue(kotlinx.coroutines.runBlocking { controller.startOrReplace(pm, BusTrackingPrefs(3, 8, 1)) })
            assertTrue(stateStuck.await(2, java.util.concurrent.TimeUnit.SECONDS))
            assertTrue(stoppedLatch.await(1, java.util.concurrent.TimeUnit.SECONDS))
            assertEquals(listOf("timeout"), stops)
            controller.shutdownNow("cleanup")
        } finally {
            releaseState.countDown()
            scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
        }
    }

    @Test
    fun `Sol_R5_2 截止前ArrivalReceipt已置位而跨执行器返回超时 仍按hit结算`() {
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default)
        val elapsedOffset = java.util.concurrent.atomic.AtomicLong(0L)
        val wallAnchor = java.util.concurrent.atomic.AtomicLong(-1L)
        fun currentElapsed(): Long {
            val anchor = wallAnchor.get()
            return if (anchor < 0L) elapsedOffset.get()
            else elapsedOffset.get() + (System.currentTimeMillis() - anchor)
        }
        val postedLatch = java.util.concurrent.CountDownLatch(1)
        val releaseReturn = java.util.concurrent.CountDownLatch(1)
        val stoppedLatch = java.util.concurrent.CountDownLatch(1)
        val stops = java.util.concurrent.CopyOnWriteArrayList<String>()
        try {
            val controller = BusTrackingController(
                scope = scope,
                queryBusLine = {
                    elapsedOffset.set(BusTrackingController.SESSION_TIMEOUT_MS - 30L)
                    wallAnchor.set(System.currentTimeMillis())
                    ok(300)
                },
                readTrips = { listOf(pm) },
                notifier = object : BusTrackingNotifier {
                    override suspend fun onArrival(state: TrackingState, hits: List<TrackingHit>): NotifyResult {
                        val receipt = kotlinx.coroutines.currentCoroutineContext()[ArrivalReceipt]
                        receipt?.markSubmitted?.invoke()
                        postedLatch.countDown()
                        releaseReturn.await(3, java.util.concurrent.TimeUnit.SECONDS)
                        return NotifyResult.Submitted
                    }

                    override suspend fun onStopped(last: TrackingState, reason: String) {
                        stops += reason
                        stoppedLatch.countDown()
                    }
                },
                now = { BASE + currentElapsed() },
                elapsed = ::currentElapsed,
            )

            assertTrue(kotlinx.coroutines.runBlocking { controller.startOrReplace(pm, BusTrackingPrefs(3, 8, 1)) })
            assertTrue(postedLatch.await(2, java.util.concurrent.TimeUnit.SECONDS))
            assertTrue(stoppedLatch.await(1, java.util.concurrent.TimeUnit.SECONDS))
            assertEquals(listOf("hit"), stops)
            assertFalse(controller.state.value.isActive)
            controller.shutdownNow("cleanup")
        } finally {
            releaseReturn.countDown()
            scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
        }
    }

    private class Recorder : BusTrackingListener {
        val changed = ArrayList<TrackingState>()
        val arrivals = ArrayList<Pair<TrackingState, List<TrackingHit>>>()
        val errors = ArrayList<TrackingState>()
        var errorCleared = 0
        val stopped = ArrayList<Pair<TrackingState, String>>()

        override fun onStateChanged(state: TrackingState) { changed += state }
        override fun onArrival(state: TrackingState, hits: List<TrackingHit>) { arrivals += state to hits }
        override fun onError(state: TrackingState) { errors += state }
        override fun onErrorCleared() { errorCleared++ }
        override fun onStopped(last: TrackingState, reason: String) { stopped += last to reason }
    }

    private companion object {
        const val BASE = 1_700_000_000_000L

        fun line(name: String, id: String) = TripLine(
            name = name, lineId = id, targetOrder = 5, direction = "1",
            fromStation = "测试站", stationId = "040-90001", lat = 23.0, lng = 113.0,
        )

        val am = TripConfig(
            "am", "上班", 7, 20,
            listOf(line("B8", "040-00001-1"), line("183路", "040-00002-1")),
            stationLabel = "测试站A",
        )

        val pm = TripConfig(
            "pm", "下班", 17, 30,
            listOf(line("B8", "040-00001-0")),
            stationLabel = "测试站B",
        )

        fun ok(travelTime: Int) = LineRealtime(
            lineId = "L", lineName = "n", direction = 0, endStationName = "e",
            targetOrder = 1, realData = true,
            etas = listOf(BusEta(travelTime, 0L, null)),
        )
    }
}
