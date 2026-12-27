package com.mar.miwidget.config

import com.mar.miwidget.client.quota.QuotaConfigException
import com.mar.miwidget.config.QuotaSettings.Endpoint
import com.mar.miwidget.config.QuotaSettings.EndpointRead
import com.mar.miwidget.config.QuotaSettings.WriteStatus
import com.mar.miwidget.data.*
import com.mar.miwidget.work.ExperienceHarness
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class QuotaSettingsTest {
    private val credentials = Endpoint("https://relay.example", "token")

    @Test
    fun `写盘失败仍重读实际配置且保留未写入结果`() = runTest {
        val previous = EndpointRead.Valid(credentials, 1)
        val result = QuotaSettings.write(
            endpoint = null,
            change = { fail("expected persistence failure, got ${it()::class.simpleName}") },
            persist = { throw IOException() },
            read = { previous },
        )
        assertEquals(WriteStatus.NotWritten, result.status)
        assertEquals(previous, result.actual)
    }

    @Test
    fun `保存和清空写盘后对账失败会重读实际配置`() = runTest {
        for (input in listOf(credentials, null)) {
            val saved = if (input == null) EndpointRead.Missing(2) else EndpointRead.Valid(input, 2)
            val actual = if (input == null) EndpointRead.Missing(3) else EndpointRead.Valid(input, 3)
            val result = QuotaSettings.write(
                endpoint = input,
                change = {
                    assertEquals(saved, it())
                    throw IOException()
                },
                persist = { saved },
                read = { actual },
            )
            assertEquals(WriteStatus.ReconcilePending, result.status)
            assertEquals(actual, result.actual)
        }
    }

    @Test
    fun `凭证写入后读回仍失败保留对账失败阶段`() = runTest {
        val result = QuotaSettings.write(
            endpoint = credentials,
            change = {
                assertEquals(EndpointRead.Valid(credentials, 2), it())
                throw IOException()
            },
            persist = { EndpointRead.Valid(credentials, 2) },
            read = { throw IOException() },
        )
        assertEquals(WriteStatus.ReconcilePending, result.status)
        assertEquals(EndpointRead.ReadFailed, result.actual)
    }

    @Test
    fun `非法地址或认证头不会进入写事务`() = runTest {
        for ((input, reason) in listOf(
            Endpoint("http://", "token") to "地址格式不正确",
            credentials.copy(token = "token\r\nInjected: value") to "认证头不允许",
        )) {
            try {
                QuotaSettings.write(
                    endpoint = input,
                    change = { error("invalid input reached transaction") },
                    persist = { error("invalid input reached storage") },
                    read = { error("unexpected read") },
                )
                fail("expected QuotaConfigException")
            } catch (e: QuotaConfigException) {
                assertTrue(e.message.orEmpty().contains(reason))
            }
        }
    }

    @Test
    fun `写入取消原样传播且不启动失败重读`() = runTest {
        val cancelled = CancellationException()
        try {
            QuotaSettings.write(
                endpoint = credentials,
                change = { fail("expected cancellation, got ${it()::class.simpleName}") },
                persist = { throw cancelled },
                read = { error("unexpected read") },
            )
            fail("expected CancellationException")
        } catch (e: CancellationException) {
            assertSame(cancelled, e)
        }
    }

    @Test
    fun `Missing 与 ReadFailed 可区分`() = runTest {
        assertEquals(QuotaSettings.EndpointRead.Missing(7), QuotaSettings.readVersioned { QuotaSettings.EndpointRead.Missing(7) })
        assertEquals(QuotaSettings.EndpointRead.ReadFailed, QuotaSettings.readVersioned { throw IOException() })
    }

    @Test
    fun `清空后两库版本不一致先对账再展示`() = runTest {
        val h = ExperienceHarness(this)
        val stored = QuotaSnapshot(h.now, listOf(QuotaItemRow(QuotaItemKey("glm", window = "5h"), usedPct = 89.0)))
        h.state = UiState(endpointRevision = 2, quota = stored, quotaEntry = Entry(stored))
        h.endpoint = QuotaSettings.EndpointRead.Missing(3)
        h.setDisplay(QuotaDisplaySettings.DisplayConfig())
        assertEquals(PanelStatus.Reading, Projections.widget(h.engine.inputs.value, h.now, h.zone).quota.status)
        h.engine.reconcile()
        val panel = Projections.widget(h.engine.inputs.value, h.now, h.zone).quota
        assertEquals(ResourceKey.Quota(3), panel.key)
        assertEquals(PanelStatus.Unconfigured, panel.status)
        assertTrue(panel.cells.isEmpty())
        assertNull(h.state.quota)
        assertEquals(Entry<QuotaSnapshot>(), h.state.quotaEntry)
    }
}
