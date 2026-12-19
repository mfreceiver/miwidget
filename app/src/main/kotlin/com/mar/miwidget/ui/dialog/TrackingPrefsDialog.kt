package com.mar.miwidget.ui.dialog

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mar.miwidget.config.BusTrackingPrefs
import com.mar.miwidget.config.BusTrackingSettings

/** 点「关注」前的通知门禁结论。 */
internal enum class TrackingGate {
    /** 可以直接发起关注。 */
    START,

    /** Android 13+ 尚未授权 `POST_NOTIFICATIONS`：先弹系统授权框。 */
    ASK_PERMISSION,

    /** 应用通知总开关关闭（授权框也救不了）：引导去系统通知设置。 */
    GUIDE,
}

/**
 * @param sdkInt `Build.VERSION.SDK_INT`
 * @param permissionGranted `POST_NOTIFICATIONS` 授权状态；API < 33 无此权限，传 null
 * @param notificationsEnabled `NotificationManagerCompat.areNotificationsEnabled()`
 */
internal fun trackingGate(sdkInt: Int, permissionGranted: Boolean?, notificationsEnabled: Boolean): TrackingGate = when {
    // Android 13+ 首装尚未授权时 areNotificationsEnabled() 也为 false，优先弹系统权限框
    sdkInt >= 33 && permissionGranted == false -> TrackingGate.ASK_PERMISSION
    !notificationsEnabled -> TrackingGate.GUIDE
    else -> TrackingGate.START
}

/** 预设里可步进的三项；步进最小都是 1，上限见 [max]。 */
internal enum class TrackingField(val label: String, val max: Int) {
    MIN("最小分钟", BusTrackingSettings.MAX_RANGE_MINUTES),
    MAX("最大分钟", BusTrackingSettings.MAX_RANGE_MINUTES),
    INTERVAL("查询间隔", BusTrackingSettings.MAX_INTERVAL_MINUTES),
}

/** 单个数值步进一次 ±1：夹在 `[1, max]`，不越界。 */
internal fun stepValue(value: Int, max: Int, delta: Int): Int =
    (value + delta).coerceIn(BusTrackingSettings.MIN_INTERVAL_MINUTES, max)

/** 预设步进：区间大小关系不在这里管，交给 [BusTrackingSettings.validate] 在保存时提示。 */
internal fun stepTrackingPrefs(prefs: BusTrackingPrefs, field: TrackingField, delta: Int): BusTrackingPrefs = when (field) {
    TrackingField.MIN -> prefs.copy(minMinutes = stepValue(prefs.minMinutes, TrackingField.MIN.max, delta))
    TrackingField.MAX -> prefs.copy(maxMinutes = stepValue(prefs.maxMinutes, TrackingField.MAX.max, delta))
    TrackingField.INTERVAL -> prefs.copy(intervalMinutes = stepValue(prefs.intervalMinutes, TrackingField.INTERVAL.max, delta))
}

/**
 * 全局关注预设对话框：最小 / 最大分钟（闭区间）与查询间隔，三个步进器（最小 1）。
 * 最小 > 最大时给出校验文案并禁用保存；保存交由调用方写 [BusTrackingSettings] 并通知运行中的会话。
 */
@Composable
fun TrackingPrefsDialog(
    initial: BusTrackingPrefs,
    onDismiss: () -> Unit,
    onSave: (BusTrackingPrefs) -> Unit,
) {
    var min by rememberSaveable { mutableIntStateOf(initial.minMinutes) }
    var max by rememberSaveable { mutableIntStateOf(initial.maxMinutes) }
    var interval by rememberSaveable { mutableIntStateOf(initial.intervalMinutes) }
    val prefs = BusTrackingPrefs(minMinutes = min, maxMinutes = max, intervalMinutes = interval)
    val violation = BusTrackingSettings.validate(prefs)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("关注预设") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    "车辆剩余到站时间落在区间内（含两端）提醒一次；预设对所有行程生效，关注中修改立即生效。",
                    fontSize = 12.5.sp, color = MaterialTheme.colorScheme.outline,
                )
                StepperRow(TrackingField.MIN, min) { min = it }
                StepperRow(TrackingField.MAX, max) { max = it }
                StepperRow(TrackingField.INTERVAL, interval) { interval = it }
                violation?.let { Text(it, fontSize = 12.5.sp, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(enabled = violation == null, onClick = { onSave(prefs) }) { Text("保存") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

@Composable
private fun StepperRow(field: TrackingField, value: Int, onChange: (Int) -> Unit) {
    val lowest = BusTrackingSettings.MIN_INTERVAL_MINUTES
    Row(Modifier.fillMaxWidth().height(44.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            field.label, fontSize = 14.sp, fontWeight = FontWeight.Medium,
            modifier = Modifier.weight(1f),
        )
        TextButton(
            onClick = { onChange(stepValue(value, field.max, -1)) },
            enabled = value > lowest,
            contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp),
            modifier = Modifier.size(40.dp),
        ) { Text("−", fontSize = 18.sp) }
        Text(
            "$value 分", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            modifier = Modifier.width(56.dp),
        )
        TextButton(
            onClick = { onChange(stepValue(value, field.max, +1)) },
            enabled = value < field.max,
            contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp),
            modifier = Modifier.size(40.dp),
        ) { Text("+", fontSize = 18.sp) }
    }
}

/** 通知未开启时的引导：去系统通知设置（关注提醒全靠通知，没有通知就没有提醒）。 */
@Composable
internal fun NotificationGuideDialog(onDismiss: () -> Unit, onOpenSettings: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("通知未开启") },
        text = {
            Text(
                "关注到站提醒通过通知发送，当前 MiWidget 的通知已关闭。请在系统设置中允许通知后再试。",
                modifier = Modifier.padding(bottom = 4.dp),
            )
        },
        confirmButton = { TextButton(onClick = onOpenSettings) { Text("去设置") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}
