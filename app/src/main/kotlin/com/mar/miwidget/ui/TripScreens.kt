package com.mar.miwidget.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.mar.miwidget.config.TripConfig
import com.mar.miwidget.config.TripConfigCodec
import com.mar.miwidget.config.TripLine
import com.mar.miwidget.config.TripTransfer
import com.mar.miwidget.config.timed
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TripListScreen(
    trips: List<TripConfig>,
    onBack: () -> Unit,
    onEdit: (TripConfig) -> Unit,
    onAdd: () -> Unit,
    onImport: (TripConfig) -> Unit,
    onDuplicate: (String) -> Unit,
) {
    var showImport by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("公交行程") },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回") }
                },
                actions = {
                    TextButton(onClick = { showImport = true }) { Text("导入") }
                    IconButton(onClick = onAdd) { Icon(Icons.Default.Add, "新增") }
                },
            )
        },
    ) { pad ->
        if (trips.isEmpty()) {
            Column(
                Modifier.padding(pad).fillMaxSize().padding(32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Text("未配置行程", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.padding(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Button(onClick = onAdd) { Text("新增") }
                    OutlinedButton(onClick = { showImport = true }) { Text("导入") }
                }
            }
        } else {
            LazyColumn(Modifier.padding(pad).fillMaxSize()) {
                items(trips, key = { it.id }) { t ->
                    Row(
                        Modifier.fillMaxWidth()
                            .clickable { onEdit(t) }
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(t.name, style = MaterialTheme.typography.titleMedium)
                            Text(
                                tripSubtitle(t),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.outline,
                            )
                        }
                        TextButton(onClick = { onDuplicate(t.id) }) { Text("复制") }
                    }
                    HorizontalDivider(
                        Modifier.padding(horizontal = 16.dp),
                        color = MaterialTheme.colorScheme.outlineVariant,
                    )
                }
            }
        }
    }

    if (showImport) {
        ImportDialog(
            onDismiss = { showImport = false },
            onConfirm = { onImport(it); showImport = false },
        )
    }
}

/** 导入单条行程：粘贴 Base64 串 → 解码校验（失败当场报错、不写任何数据）→ 回调新增（重名自动加序号）。 */
@Composable
private fun ImportDialog(onDismiss: () -> Unit, onConfirm: (TripConfig) -> Unit) {
    var text by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    val clipboard = LocalContext.current.getSystemService(ClipboardManager::class.java)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("导入行程") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it; error = null },
                    label = { Text("粘贴导出串") },
                    minLines = 4,
                    maxLines = 8,
                    modifier = Modifier.fillMaxWidth(),
                    isError = error != null,
                    supportingText = error?.let { { Text(it) } },
                )
                TextButton(onClick = {
                    clipboard?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()?.let { text = it; error = null }
                }) { Text("从剪贴板粘贴") }
            }
        },
        confirmButton = {
            TextButton(
                enabled = text.isNotBlank(),
                onClick = {
                    runCatching { TripTransfer.decode(text) }
                        .onSuccess(onConfirm)
                        .onFailure { error = it.message ?: "导入串不合法" }
                },
            ) { Text("导入") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

private val TripDraftSaver: Saver<TripDraft, String> = Saver(
    save = { d ->
        val nums = d.lineNumbers.entries.joinToString("|") { (i, n) -> "$i,${n.targetOrder},${n.lat},${n.lng}" }
        TripConfigCodec.encodeOne(d.trip) + "\n" + nums
    },
    restore = { restoreDraft(it) },
)

private fun restoreDraft(raw: String): TripDraft {
    val lines = raw.split("\n", limit = 2)
    val trip = TripConfigCodec.decodeOne(lines[0])
    val nums = lines.getOrNull(1)?.split("|")?.mapNotNull { part ->
        val f = part.split(",")
        if (f.size == 4) f[0].toIntOrNull()?.let { i ->
            i to LineNumbers(f[1], f[2], f[3])
        } else null
    }?.toMap() ?: emptyMap()
    return TripDraft(trip, nums)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TripEditScreen(
    trip: TripConfig,
    exists: Boolean,
    onBack: () -> Unit,
    onSave: (TripConfig) -> Unit,
    onDelete: () -> Unit,
    onDuplicate: () -> Unit,
) {
    var draft by rememberSaveable(trip.id, stateSaver = TripDraftSaver) { mutableStateOf(trip.toDraft()) }
    var showTimePicker by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    var confirmDelete by remember { mutableStateOf(false) }
    val clipboard = LocalContext.current.getSystemService(ClipboardManager::class.java)

    val scroll = rememberScrollState()
    val scope = rememberCoroutineScope()

    fun updateDraft(updated: TripDraft) {
        draft = updated
        error = null
    }

    fun trySave() {
        val resolved = draft.resolve { error = it }
        if (resolved == null) {
            scope.launch { scroll.animateScrollTo(0) }
        } else {
            onSave(resolved)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("编辑行程") },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回") }
                },
                actions = {
                    if (exists) {
                        TextButton(onClick = {
                            clipboard?.setPrimaryClip(ClipData.newPlainText(null, TripTransfer.encode(trip))) ?: return@TextButton
                            Toast.makeText(context, "已复制导出串", Toast.LENGTH_SHORT).show()
                        }) { Text("导出") }
                        TextButton(onClick = onDuplicate) { Text("复制") }
                    }
                    TextButton(onClick = { trySave() }) { Text("保存") }
                },
            )
        },
    ) { pad ->
        Column(
            Modifier.padding(pad).fillMaxSize()
                .verticalScroll(scroll)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            error?.let { SettingsFeedback(it, isError = true) }
            OutlinedTextField(
                value = draft.trip.name,
                onValueChange = { updateDraft(draft.copy(trip = draft.trip.copy(name = it))) },
                label = { Text("名称") },
                modifier = Modifier.fillMaxWidth(),
                isError = draft.trip.name.isBlank(),
                supportingText = if (draft.trip.name.isBlank()) { { Text("名称不能为空") } } else null,
            )
            ToggleRow("设置时点", draft.trip.timed) { on ->
                val updated = if (on) draft.trip.copy(hour = draft.trip.hour ?: 8, minute = draft.trip.minute ?: 0)
                else draft.trip.copy(hour = null, minute = null)
                updateDraft(draft.copy(trip = updated))
            }
            if (draft.trip.timed) {
                Button(onClick = { showTimePicker = true }) {
                    Text("时点：%02d:%02d".format(draft.trip.hour, draft.trip.minute))
                }
            }

            draft.trip.lines.forEachIndexed { i, line ->
                LineEditor(
                    index = i + 1,
                    line = line,
                    numbers = draft.lineNumbers[i] ?: LineNumbers(line.targetOrder.toString(), line.lat.toString(), line.lng.toString()),
                    onChange = { updated ->
                        val lines = draft.trip.lines.toMutableList().apply { set(i, updated) }
                        updateDraft(draft.copy(trip = draft.trip.copy(lines = lines)))
                    },
                    onNumbersChange = { n -> updateDraft(draft.copy(lineNumbers = draft.lineNumbers + (i to n))) },
                    onDelete = {
                        val updated = draft.copy(
                            trip = draft.trip.copy(lines = draft.trip.lines.filterIndexed { j, _ -> j != i }),
                            lineNumbers = draft.lineNumbers.removeLineAt(i),
                        )
                        updateDraft(updated)
                    },
                )
            }
            Button(onClick = {
                val blank = TripLine(name = "", lineId = "", targetOrder = 0, direction = "1", fromStation = "", stationId = "", lat = 0.0, lng = 0.0)
                val idx = draft.trip.lines.size
                val updated = draft.copy(
                    trip = draft.trip.copy(lines = draft.trip.lines + blank),
                    lineNumbers = draft.lineNumbers + (idx to LineNumbers("0", "0.0", "0.0")),
                )
                updateDraft(updated)
            }) { Text("+ 加线路") }
            if (exists) {
                Spacer(Modifier.padding(top = 16.dp))
                OutlinedButton(
                    onClick = { confirmDelete = true },
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                ) { Text("删除行程") }
            }
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("删除行程") },
            text = { Text("确定删除「${trip.name}」？不可恢复。") },
            confirmButton = { TextButton(onClick = { confirmDelete = false; onDelete() }) { Text("删除") } },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("取消") } },
        )
    }

    if (showTimePicker) {
        val state = rememberTimePickerState(initialHour = draft.trip.hour ?: 8, initialMinute = draft.trip.minute ?: 0, is24Hour = true)
        AlertDialog(
            onDismissRequest = { showTimePicker = false },
            confirmButton = {
                TextButton(onClick = {
                    updateDraft(draft.copy(trip = draft.trip.copy(hour = state.hour, minute = state.minute)))
                    showTimePicker = false
                }) { Text("确定") }
            },
            dismissButton = { TextButton(onClick = { showTimePicker = false }) { Text("取消") } },
            text = { TimePicker(state = state) },
        )
    }
}

@Composable
private fun ToggleRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label)
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun LineEditor(
    index: Int,
    line: TripLine,
    numbers: LineNumbers,
    onChange: (TripLine) -> Unit,
    onNumbersChange: (LineNumbers) -> Unit,
    onDelete: () -> Unit,
) {
    Column(
        Modifier.fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainer, RoundedCornerShape(16.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("线路 $index", style = MaterialTheme.typography.titleSmall)
            IconButton(onClick = onDelete) { Icon(Icons.Default.Delete, "删线路") }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = line.name,
                onValueChange = { onChange(line.copy(name = it)) },
                label = { Text("线路名") },
                modifier = Modifier.weight(1f),
            )
            OutlinedTextField(
                value = line.direction,
                onValueChange = { onChange(line.copy(direction = it)) },
                label = { Text("方向0/1") },
                modifier = Modifier.weight(0.6f),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            )
        }
        OutlinedTextField(
            value = line.lineId,
            onValueChange = { onChange(line.copy(lineId = it)) },
            label = { Text("lineId") },
            modifier = Modifier.fillMaxWidth(),
            isError = line.lineId.isBlank(),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = numbers.targetOrder,
                onValueChange = { onNumbersChange(numbers.copy(targetOrder = it)) },
                label = { Text("targetOrder") },
                modifier = Modifier.weight(1f),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            )
            OutlinedTextField(
                value = line.stationId,
                onValueChange = { onChange(line.copy(stationId = it)) },
                label = { Text("stationId") },
                modifier = Modifier.weight(1.4f),
                isError = line.stationId.isBlank(),
            )
        }
        OutlinedTextField(
            value = line.fromStation,
            onValueChange = { onChange(line.copy(fromStation = it)) },
            label = { Text("起点站名") },
            modifier = Modifier.fillMaxWidth(),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = numbers.lat,
                onValueChange = { onNumbersChange(numbers.copy(lat = it)) },
                label = { Text("纬度") },
                modifier = Modifier.weight(1f),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            )
            OutlinedTextField(
                value = numbers.lng,
                onValueChange = { onNumbersChange(numbers.copy(lng = it)) },
                label = { Text("经度") },
                modifier = Modifier.weight(1f),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            )
        }
    }
}
