package com.mar.miwidget.ui

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.mar.miwidget.client.quota.QuotaConfigException
import com.mar.miwidget.client.quota.QuotaEndpoint
import com.mar.miwidget.config.QuotaSettings
import com.mar.miwidget.debuglog.DebugLog
import com.mar.miwidget.work.Experience
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import java.time.ZoneId

internal enum class QuotaSettingsStatus(val label: String) {
    Loading(""),
    Configured("已配置"),
    Unconfigured("未配置"),
    ReadFailed("读取已保存设置失败"),
}

internal fun quotaSettingsStatus(read: QuotaSettings.EndpointRead): QuotaSettingsStatus = when (read) {
    is QuotaSettings.EndpointRead.Valid -> QuotaSettingsStatus.Configured
    is QuotaSettings.EndpointRead.Missing -> QuotaSettingsStatus.Unconfigured
    QuotaSettings.EndpointRead.ReadFailed -> QuotaSettingsStatus.ReadFailed
}

internal class QuotaSettingsProbe(private val scope: CoroutineScope) {
    private var job by mutableStateOf<Job?>(null)
    val running: Boolean get() = job != null
    var result by mutableStateOf<QuotaEndpoint.Probe?>(null)
        private set

    fun start(query: suspend () -> QuotaEndpoint.Probe?) {
        if (running) return
        result = null
        val request = scope.launch(start = CoroutineStart.LAZY) {
            try {
                val response = query()
                ensureActive()
                result = response
            } finally {
                if (job === coroutineContext[Job]) job = null
            }
        }
        job = request
        request.start()
    }

    fun invalidate() {
        job?.cancel()
        job = null
        result = null
    }
}

/** 已保存后只显示配置状态，改动凭证需先清空。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun QuotaSettingsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var urlText by remember { mutableStateOf("") }
    val tokenState = remember { TextFieldState() }
    var tokenVisible by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf(QuotaSettingsStatus.Loading) }
    var readAttempt by remember { mutableIntStateOf(0) }
    var writing by remember { mutableStateOf(false) }
    var writeError by remember { mutableStateOf<String?>(null) }
    val probe = remember(scope) { QuotaSettingsProbe(scope) }
    LaunchedEffect(context, readAttempt) {
        status = quotaSettingsStatus(QuotaSettings.readVersioned(context))
    }

    fun runProbe() {
        if (writing) return
        val saved = status == QuotaSettingsStatus.Configured
        val draftUrl = urlText
        val draftToken = tokenState.text.toString()
        probe.start {
            val stored = if (saved) QuotaSettings.readVersioned(context) else null
            currentCoroutineContext().ensureActive()
            if (stored != null && stored !is QuotaSettings.EndpointRead.Valid) {
                status = quotaSettingsStatus(stored)
                return@start null
            }
            QuotaEndpoint.probeCancellable(
                stored?.endpoint?.url ?: draftUrl,
                stored?.endpoint?.token ?: draftToken,
                stored?.revision,
            ) { DebugLog.log("QuotaClient", it) }
        }
    }

    fun changeCredentials(clear: Boolean) {
        val expected = if (clear) QuotaSettingsStatus.Configured else QuotaSettingsStatus.Unconfigured
        if (writing || status != expected) return
        writing = true
        writeError = null
        probe.invalidate()
        val url = urlText
        val token = tokenState.text.toString()
        scope.launch {
            val action = if (clear) "清空" else "保存"
            try {
                val result = if (clear) {
                    Experience.clearQuotaEndpoint(context)
                } else {
                    Experience.saveQuotaEndpoint(context, url, token)
                }
                status = quotaSettingsStatus(result.actual)
                if (result.status != QuotaSettings.WriteStatus.NotWritten || status == QuotaSettingsStatus.Configured) {
                    urlText = ""
                    tokenState.clearText()
                    tokenVisible = false
                }
                when (result.status) {
                    QuotaSettings.WriteStatus.Applied ->
                        Toast.makeText(context, "已$action", Toast.LENGTH_SHORT).show()
                    QuotaSettings.WriteStatus.NotWritten ->
                        writeError = "${action}失败，凭证未写入"
                    QuotaSettings.WriteStatus.ReconcilePending ->
                        writeError = "凭证已$action，组件状态暂未同步"
                }
            } catch (e: QuotaConfigException) {
                writeError = QuotaEndpoint.describe(e)
            } finally {
                writing = false
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("额度接口设置") },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回") }
                },
                actions = {
                    if (status == QuotaSettingsStatus.Unconfigured) {
                        TextButton(
                            enabled = !writing && urlText.isNotBlank() && tokenState.text.isNotBlank(),
                            onClick = { changeCredentials(clear = false) },
                        ) { Text("保存") }
                    }
                },
            )
        },
    ) { pad ->
        Column(
            Modifier.padding(pad).fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            val probing = probe.running
            when (status) {
                QuotaSettingsStatus.Configured -> {
                    Text(status.label, style = MaterialTheme.typography.titleMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        OutlinedButton(enabled = !probing && !writing, onClick = { runProbe() }) {
                            Text(if (probing) "测试中…" else "测试连接")
                        }
                        OutlinedButton(enabled = !writing, onClick = { confirmClear = true }) {
                            Text("清空")
                        }
                    }
                }
                QuotaSettingsStatus.Unconfigured -> {
                    OutlinedTextField(
                        value = urlText,
                        onValueChange = {
                            if (!writing) {
                                urlText = it
                                writeError = null
                                probe.invalidate()
                            }
                        },
                        enabled = !writing,
                        label = { Text("查询地址") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    )
                    OutlinedSecureTextField(
                        state = tokenState,
                        inputTransformation = {
                            if (writing) {
                                revertAllChanges()
                            } else {
                                writeError = null
                                probe.invalidate()
                            }
                        },
                        enabled = !writing,
                        label = { Text("Bearer Token") },
                        modifier = Modifier.fillMaxWidth(),
                        textObfuscationMode = if (tokenVisible) TextObfuscationMode.Visible else TextObfuscationMode.Hidden,
                        trailingIcon = {
                            TextButton(
                                onClick = { tokenVisible = !tokenVisible },
                                enabled = !writing,
                            ) { Text(if (tokenVisible) "隐藏" else "显示") }
                        },
                    )
                    OutlinedButton(
                        enabled = !probing && !writing && urlText.isNotBlank() && tokenState.text.isNotBlank(),
                        onClick = { runProbe() },
                    ) { Text(if (probing) "测试中…" else "测试连接") }
                }
                QuotaSettingsStatus.ReadFailed -> {
                    Text(status.label, color = MaterialTheme.colorScheme.error)
                    OutlinedButton(onClick = {
                        status = QuotaSettingsStatus.Loading
                        readAttempt++
                    }) { Text("重试读取") }
                }
                QuotaSettingsStatus.Loading -> Text("正在读取已保存设置…")
            }
            writeError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            when (val result = probe.result) {
                is QuotaEndpoint.Probe.Success -> SettingsFeedback(
                    quotaConnectionSuccess(result.snapshot.observedEpochSeconds, System.currentTimeMillis(), ZoneId.systemDefault()),
                    isError = false,
                )
                is QuotaEndpoint.Probe.Failure -> SettingsFeedback(result.message, isError = true)
                null -> Unit
            }

            QuotaDisplayControls()
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("清空额度凭证") },
            text = { Text("清空后需重新填写查询地址与 Token，确定继续？") },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmClear = false
                        changeCredentials(clear = true)
                    },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                ) { Text("清空") }
            },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("取消") } },
        )
    }
}

internal fun quotaConnectionSuccess(observedEpochSeconds: Long?, now: Long, zone: ZoneId): String {
    val observed = observedEpochSeconds ?: return "连接正常"
    return "连接正常 · 上游数据 ${Fmt.pastLabel(observed * 1000L, now, zone)}"
}

@Composable
internal fun SettingsFeedback(message: String, isError: Boolean) {
    val colors = MaterialTheme.colorScheme
    Text(
        message,
        color = if (isError) colors.onErrorContainer else colors.onPrimaryContainer,
        style = MaterialTheme.typography.bodySmall,
        modifier = Modifier.fillMaxWidth()
            .semantics { liveRegion = LiveRegionMode.Polite }
            .background(if (isError) colors.errorContainer else colors.primaryContainer, RoundedCornerShape(10.dp))
            .padding(horizontal = 12.dp, vertical = 8.dp),
    )
}
