package com.mar.miwidget.ui

import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.mar.miwidget.config.QuotaDisplaySettings
import com.mar.miwidget.data.QuotaDisplayResolver
import com.mar.miwidget.data.QuotaItemRow
import com.mar.miwidget.data.QuotaNaming
import com.mar.miwidget.work.Experience
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun QuotaDisplayControls() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val inputs = remember(context) { Experience.inputs(context) }
    val input by inputs.collectAsState()
    val display = input.quotaDisplay
    val items = display?.items.orEmpty()
    val order = items.map { it.id }
    val revision = input.state?.endpointRevision ?: 0
    var saving by remember { mutableStateOf(false) }
    val editable = display != null && !saving
    var renaming by remember { mutableStateOf<Pair<String, Long>?>(null) }
    var gesture by remember { mutableStateOf<QuotaDisplaySettings.SortGesture?>(null) }
    var gestureRevision by remember { mutableLongStateOf(0L) }
    var dragDistance by remember { mutableFloatStateOf(0f) }
    val itemHeight = 68.dp
    val itemSpacing = 4.dp
    val itemStep = with(LocalDensity.current) { (itemHeight + itemSpacing).toPx() }
    val latestOrder by rememberUpdatedState(order)
    val latestRevision by rememberUpdatedState(revision)
    val latestStep by rememberUpdatedState(itemStep)
    fun destination(start: QuotaDisplaySettings.SortGesture, distance: Float, step: Float): Int =
        start.startIndex + (distance / step).toInt()

    val targetIndex = gesture?.let { destination(it, dragDistance, itemStep) } ?: 0
    val preview = gesture?.takeIf { gestureRevision == revision }?.preview(order, targetIndex)
    val itemById = items.associateBy { it.id }
    val shownItems = preview?.map(itemById::getValue) ?: items
    val dragOffsetY = dragDistance - (targetIndex - (gesture?.startIndex ?: 0)) * itemStep

    fun cancelDrag() {
        gesture = null
        dragDistance = 0f
    }

    LaunchedEffect(order, revision) {
        val start = gesture
        if (start != null && (start.startOrder != order || gestureRevision != revision)) cancelDrag()
        val rename = renaming
        if (rename != null && (rename.first !in itemById || rename.second != revision)) renaming = null
    }

    fun save(
        id: String,
        expectedRevision: Long,
        optimistic: ((QuotaDisplaySettings.DisplayConfig) -> QuotaDisplaySettings.DisplayConfig)? = null,
        write: suspend (List<QuotaItemRow>) -> QuotaDisplaySettings.DisplayConfig,
    ) {
        if (saving) return
        saving = true
        scope.launch {
            try {
                Experience.editQuotaDisplay(context, expectedRevision, id, optimistic, write)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                Toast.makeText(context, "保存失败", Toast.LENGTH_SHORT).show()
            } finally {
                saving = false
            }
        }
    }

    fun editItem(
        id: String,
        expectedRevision: Long,
        edit: QuotaDisplaySettings.(QuotaDisplaySettings.DisplayConfig) -> QuotaDisplaySettings.DisplayConfig,
    ) {
        val transform: (QuotaDisplaySettings.DisplayConfig) -> QuotaDisplaySettings.DisplayConfig =
            { config -> QuotaDisplaySettings.edit(config) }
        save(id, expectedRevision, transform) { QuotaDisplaySettings.edit(context, transform) }
    }

    Column(verticalArrangement = Arrangement.spacedBy(itemSpacing)) {
        Text("显示范围与排序", style = MaterialTheme.typography.titleMedium)
        Text(
            "长按右侧手柄拖动排序，点名称可改名；2×1 显前 2 项，弹窗显全部启用项",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.outline,
        )
    }
    if (items.isEmpty()) {
        Text(
            if (display == null) "正在读取额度显示设置…" else "配置查询地址并刷新后，这里会出现可显示的额度项",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.outline,
        )
    }

    Column(
        Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(itemSpacing),
    ) {
        shownItems.forEach { item ->
            key(item.id) {
                val isDragging = preview != null && gesture?.id == item.id

                Row(
                    Modifier
                        .fillMaxWidth()
                        .height(itemHeight)
                        .then(
                            if (isDragging) {
                                Modifier
                                    .zIndex(1f)
                                    .graphicsLayer { translationY = dragOffsetY }
                                    .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(8.dp))
                            } else {
                                Modifier
                            },
                        )
                        .padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(
                        Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(6.dp))
                            .clickable(enabled = editable) { renaming = item.id to revision }
                            .padding(horizontal = 4.dp, vertical = 6.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                item.settingsBase,
                                modifier = Modifier.weight(1f, fill = false),
                                style = MaterialTheme.typography.bodyLarge,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(item.window, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
                        }
                        item.origin?.let { origin ->
                            Text(
                                origin,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.outline,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }

                    val id = item.id
                    Switch(
                        checked = item.enabled,
                        enabled = editable,
                        onCheckedChange = { enabled -> editItem(id, revision) { it.withEnabled(id, enabled) } },
                    )

                    Spacer(Modifier.width(12.dp))

                    val handleColor = MaterialTheme.colorScheme.outline
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .semantics { contentDescription = quotaSortHandleDescription(item.id, item.base) }
                            .pointerInput(item.id, editable) {
                                if (!editable) return@pointerInput
                                detectDragGesturesAfterLongPress(
                                    onDragStart = {
                                        val start = QuotaDisplaySettings.SortGesture(item.id, latestOrder)
                                        if (start.startIndex >= 0) {
                                            gesture = start
                                            gestureRevision = latestRevision
                                            dragDistance = 0f
                                        }
                                    },
                                    onDragEnd = {
                                        val start = gesture
                                        val fromRevision = gestureRevision
                                        val destination = start?.let { destination(it, dragDistance, latestStep) } ?: -1
                                        cancelDrag()
                                        if (start != null && fromRevision == latestRevision &&
                                            start.startIndex != destination && start.startOrder == latestOrder
                                        ) {
                                            save(start.id, fromRevision) { snapshotItems ->
                                                QuotaDisplayResolver.setOrder(context, start, destination, snapshotItems)
                                            }
                                        }
                                    },
                                    onDragCancel = ::cancelDrag,
                                    onDrag = { change, amount ->
                                        change.consume()
                                        gesture?.let { start ->
                                            dragDistance = (dragDistance + amount.y).coerceIn(
                                                -start.startIndex * latestStep,
                                                (start.startOrder.lastIndex - start.startIndex) * latestStep,
                                            )
                                        }
                                    },
                                )
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Canvas(modifier = Modifier.size(20.dp, 14.dp)) {
                            val barH = 2.dp.toPx()
                            drawRect(handleColor, Offset(0f, 0f), Size(size.width, barH))
                            drawRect(handleColor, Offset(0f, (size.height - barH) / 2), Size(size.width, barH))
                            drawRect(handleColor, Offset(0f, size.height - barH), Size(size.width, barH))
                        }
                    }
                }
            }
        }
    }

    val rename = renaming
    val spec = rename?.takeIf { it.second == revision }?.let { itemById[it.first] }
    if (spec != null) {
        var text by remember(rename) { mutableStateOf(spec.alias.orEmpty()) }
        AlertDialog(
            onDismissRequest = { renaming = null },
            title = { Text("自定义名称") },
            text = {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = QuotaNaming.limit(it) },
                    singleLine = true,
                    label = { Text("名称（最多 ${QuotaNaming.MAX_LABEL_CHARS} 字）") },
                    supportingText = {
                        Text(
                            buildString {
                                append("默认：${spec.settingsBase}")
                                spec.origin?.let { append("\n来源：$it") }
                            },
                        )
                    },
                )
            },
            confirmButton = {
                TextButton(enabled = editable, onClick = {
                    val alias = text
                    editItem(spec.id, revision) { it.withAlias(spec.id, alias) }
                    renaming = null
                }) { Text("确定") }
            },
            dismissButton = { TextButton(onClick = { renaming = null }) { Text("取消") } },
        )
    }
}

internal fun quotaSortHandleDescription(id: String, base: String): String = "长按拖动排序 $base（$id）"
