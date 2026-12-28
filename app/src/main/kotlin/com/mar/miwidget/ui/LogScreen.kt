package com.mar.miwidget.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.provider.MediaStore
import android.widget.Toast
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.mar.miwidget.debuglog.DebugLog

private const val LOG_FILE_NAME = "miwidget-log.txt"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LogScreen(onBack: () -> Unit) {
    val clipboard = LocalContext.current.getSystemService(ClipboardManager::class.java)
    val context = LocalContext.current
    var entries by remember { mutableStateOf(DebugLog.snapshot()) }
    var moreActions by remember { mutableStateOf(false) }

    // 导出：先删同名旧文件再插入，IS_PENDING 写完才可见，避免半截文件
    fun export(): Boolean = runCatching {
        val resolver = context.contentResolver
        resolver.query(
            MediaStore.Downloads.EXTERNAL_CONTENT_URI,
            arrayOf(MediaStore.MediaColumns._ID),
            "${MediaStore.MediaColumns.DISPLAY_NAME}=?",
            arrayOf(LOG_FILE_NAME),
            null,
        )?.use { c ->
            val idIdx = c.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
            while (c.moveToNext()) {
                resolver.delete(
                    android.net.Uri.withAppendedPath(MediaStore.Downloads.EXTERNAL_CONTENT_URI, c.getLong(idIdx).toString()),
                    null,
                    null,
                )
            }
        }
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, LOG_FILE_NAME)
            put(MediaStore.Downloads.MIME_TYPE, "text/plain")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return false
        resolver.openOutputStream(uri)?.use { it.write(DebugLog.dump().toByteArray()) }
        resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
        true
    }.getOrDefault(false)

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("调试日志") },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回") }
                },
                actions = {
                    TextButton(onClick = { entries = DebugLog.snapshot() }) { Text("刷新") }
                    TextButton(onClick = {
                        clipboard?.setPrimaryClip(ClipData.newPlainText(null, DebugLog.dump())) ?: return@TextButton
                        Toast.makeText(context, "已复制", Toast.LENGTH_SHORT).show()
                    }) { Text("复制") }
                    Box {
                        TextButton(onClick = { moreActions = true }) { Text("更多") }
                        DropdownMenu(expanded = moreActions, onDismissRequest = { moreActions = false }) {
                            DropdownMenuItem(text = { Text("导出") }, onClick = {
                                moreActions = false
                                Toast.makeText(context, if (export()) "已导出 Download" else "导出失败", Toast.LENGTH_SHORT).show()
                            })
                            DropdownMenuItem(text = { Text("清空") }, onClick = {
                                moreActions = false
                                DebugLog.clear()
                                entries = emptyList()
                            })
                        }
                    }
                },
            )
        },
    ) { pad ->
        Surface(Modifier.padding(pad).fillMaxSize()) {
            LaunchedEffect(Unit) { entries = DebugLog.snapshot() }
            val shown = remember(entries) { entries.asReversed() }
            LazyColumn(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
                item {
                    Text(
                        "共 ${entries.size} 条 · 最新在前",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.outline,
                        modifier = Modifier.padding(vertical = 4.dp),
                    )
                }
                items(shown) { e ->
                    Text(e.toString(), style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = 2.dp))
                }
            }
        }
    }
}
