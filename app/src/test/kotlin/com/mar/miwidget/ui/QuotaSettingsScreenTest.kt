package com.mar.miwidget.ui

import com.mar.miwidget.client.quota.QuotaEndpoint
import com.mar.miwidget.config.QuotaSettings
import com.mar.miwidget.config.QuotaSettings.EndpointRead
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class QuotaSettingsScreenTest {
    @Test
    fun `首读故障显示读取失败且重试可恢复已配置或未配置`() = runTest {
        val failed = QuotaSettings.readVersioned { throw IOException() }
        assertEquals(QuotaSettingsStatus.ReadFailed, quotaSettingsStatus(failed))
        assertEquals("读取已保存设置失败", quotaSettingsStatus(failed).label)

        val saved = EndpointRead.Valid(QuotaSettings.Endpoint("relay.example", "token"), 1)
        assertEquals(QuotaSettingsStatus.Configured, quotaSettingsStatus(QuotaSettings.readVersioned { saved }))
        assertEquals(QuotaSettingsStatus.Unconfigured, quotaSettingsStatus(QuotaSettings.readVersioned { EndpointRead.Missing(2) }))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `作废试连的迟到结果不会覆盖新一轮试连`() = runTest {
        val probe = QuotaSettingsProbe(this)
        val old = CompletableDeferred<QuotaEndpoint.Probe>()
        val next = CompletableDeferred<QuotaEndpoint.Probe>()
        probe.start { withContext(NonCancellable) { old.await() } }
        runCurrent()

        probe.invalidate()
        assertFalse(probe.running)
        probe.start { next.await() }
        old.complete(QuotaEndpoint.Probe.Failure("旧结果"))
        runCurrent()

        assertTrue(probe.running)
        assertNull(probe.result)
        val expected = QuotaEndpoint.Probe.Failure("新结果")
        next.complete(expected)
        runCurrent()
        assertFalse(probe.running)
        assertEquals(expected, probe.result)
        probe.invalidate()
        assertNull(probe.result)
    }
}
