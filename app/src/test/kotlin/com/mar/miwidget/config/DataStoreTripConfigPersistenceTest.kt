package com.mar.miwidget.config

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 真实 Preferences DataStore（临时文件）顺序/并发写入、真实重开、实时订阅、备份与损坏保护测试。 */
class DataStoreTripConfigPersistenceTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val tripsKey = stringPreferencesKey("trips")
    private val backupKey = stringPreferencesKey("trips_backup")
    private val seqKey = longPreferencesKey("trip_revision_sequence")

    private fun storeFile(name: String = "trip_config.preferences_pb") =
        tempFolder.root.resolve(name)

    private fun TestScope.newStore(name: String = "trip_config.preferences_pb") =
        PreferenceDataStoreFactory.create(scope = backgroundScope) { storeFile(name) }

    private fun sampleTrip(id: String, name: String) = TripConfig(
        id = id,
        name = name,
        hour = 8,
        minute = 15,
        lines = listOf(
            TripLine(
                name = "B8",
                lineId = "040-1001-1",
                targetOrder = 4,
                direction = "1",
                fromStation = "天河公交场",
                stationId = "040-st-1",
                lat = 23.1291,
                lng = 113.2644,
            ),
        ),
    )

    @Test
    fun `空文件读取返回空列表且不写入默认值`() = runTest {
        val store = newStore()
        val repo = ConfigRepository(DataStoreTripConfigPersistence(store, Mutex()))

        assertEquals(emptyList<TripConfig>(), repo.trips())
        val prefs = store.data.first()
        assertNull(prefs[tripsKey])
        assertNull(prefs[backupKey])
    }

    @Test
    fun `关闭旧 Store 后用同一文件新建 Store 重开仍可完整读回并保持保存与备份序列`() = runTest {
        val file = storeFile("reopen.preferences_pb")
        val lock = Mutex()

        val scope1 = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val store1 = PreferenceDataStoreFactory.create(scope = scope1) { file }
        val repo1 = ConfigRepository(DataStoreTripConfigPersistence(store1, lock))

        assertEquals(0L, repo1.tripsVersioned().generation)
        repo1.add(sampleTrip("trip-1", "早班"))
        assertNull(store1.data.first()[backupKey]) // 首次写入无旧值可备份
        assertEquals(1L, repo1.tripsVersioned().generation)

        val updated = sampleTrip("trip-1", "早班已改").copy(hour = 7, minute = 45)
        repo1.save(updated)
        assertEquals(2L, repo1.tripsVersioned().generation)
        val beforeSecondAdd = store1.data.first()[tripsKey]
        repo1.add(sampleTrip("trip-2", "晚班"))
        assertEquals(beforeSecondAdd, store1.data.first()[backupKey])
        assertEquals(3L, repo1.tripsVersioned().generation)

        // 真正取消第一个 DataStore 协程作用域，释放底层文件句柄
        scope1.coroutineContext[Job]!!.cancelAndJoin()

        val scope2 = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val store2 = PreferenceDataStoreFactory.create(scope = scope2) { file }
            val repo2 = ConfigRepository(DataStoreTripConfigPersistence(store2, lock))

            val snapshot = repo2.tripsVersioned()
            assertEquals(3L, snapshot.generation)
            val loaded = snapshot.trips
            assertEquals(listOf("早班已改", "晚班"), loaded.map { it.name })
            assertEquals(7, loaded[0].hour)
            assertEquals(45, loaded[0].minute)
            assertEquals(listOf(2L, 3L), loaded.map { it.revision })
            assertEquals(beforeSecondAdd, store2.data.first()[backupKey])

            // 重开后删除最高修订号(3)的行程（删除也要推进列表世代号），再新增行程验证持久化序列从 4 开始
            val afterDelete = repo2.delete("trip-2")
            assertEquals(listOf("早班已改"), afterDelete.map { it.name })
            assertEquals(4L, repo2.tripsVersioned().generation)

            val afterAdd = repo2.add(sampleTrip("trip-3", "夜班"))
            assertEquals(listOf("早班已改", "夜班"), afterAdd.map { it.name })
            assertEquals(4L, afterAdd.last().revision)
            assertEquals(4L, store2.data.first()[seqKey])
            assertEquals(5L, repo2.tripsVersioned().generation)
        } finally {
            scope2.coroutineContext[Job]!!.cancelAndJoin()
        }
    }

    @Test
    fun `写入前开始订阅 changes 可持续收到后续增改删发射`() = runTest {
        val store = newStore("changes.preferences_pb")
        val persistence = DataStoreTripConfigPersistence(store, Mutex())
        val repo = ConfigRepository(persistence)

        val emissions = mutableListOf<List<String>>()
        val collector = backgroundScope.launch {
            persistence.changes().collect { list ->
                emissions += list.map { it.name }
            }
        }
        try {
            awaitUntil { emissions.size >= 1 }
            assertEquals(emptyList<String>(), emissions[0])

            repo.add(sampleTrip("trip-1", "上班"))
            awaitUntil { emissions.size >= 2 }
            assertEquals(listOf("上班"), emissions[1])

            repo.save(sampleTrip("trip-1", "上班调整"))
            awaitUntil { emissions.size >= 3 }
            assertEquals(listOf("上班调整"), emissions[2])

            repo.delete("trip-1")
            awaitUntil { emissions.size >= 4 }
            assertEquals(emptyList<String>(), emissions[3])
        } finally {
            collector.cancel()
        }
    }

    @Test
    fun `并发写入不会丢失行程且修订序列严格连续递增`() = runTest {
        val store = newStore("concurrent.preferences_pb")
        val persistence = DataStoreTripConfigPersistence(store, Mutex())
        val repo = ConfigRepository(persistence)

        (1..12).map { i ->
            async { repo.add(sampleTrip("trip-$i", "行程$i")) }
        }.awaitAll()

        val all = repo.trips()
        assertEquals(12, all.size)
        assertEquals((1..12).map { "trip-$it" }.toSet(), all.map { it.id }.toSet())
        assertEquals((1L..12L).toList(), all.map { it.revision }.sorted())
        assertEquals(12L, store.data.first()[seqKey])
    }

    @Test
    fun `底层 JSON 损坏时拒绝解析与覆盖并保留原始损坏串与备份`() = runTest {
        val store = newStore("corrupt.preferences_pb")
        val persistence = DataStoreTripConfigPersistence(store, Mutex())
        val repo = ConfigRepository(persistence)

        repo.add(sampleTrip("trip-1", "早班"))
        val validSnapshot = store.data.first()[tripsKey]
        repo.add(sampleTrip("trip-2", "晚班"))
        store.edit { prefs -> prefs[tripsKey] = "{not-a-json-array" }

        val readFailed = runCatching { repo.trips() }.exceptionOrNull()
        assertTrue(readFailed is ConfigFormatException)

        val writeFailed = runCatching { repo.add(sampleTrip("trip-3", "夜班")) }.exceptionOrNull()
        assertTrue(writeFailed is ConfigFormatException)

        val prefs = store.data.first()
        assertEquals("{not-a-json-array", prefs[tripsKey])
        assertEquals(validSnapshot, prefs[backupKey])
    }

    private suspend fun awaitUntil(predicate: () -> Boolean) {
        withTimeout(5_000) {
            while (!predicate()) {
                kotlinx.coroutines.delay(10)
            }
        }
    }
}
