package com.mar.miwidget.ui.dialog

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mar.miwidget.ui.DialogFailure

@Composable
internal fun FailureBanner(failure: DialogFailure, onOpenSettings: (() -> Unit)? = null) {
    val tone = ink(failure.tone)
    Row(
        Modifier.fillMaxWidth()
            .background(tone.copy(alpha = 0.10f), RoundedCornerShape(10.dp))
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(failure.headline, color = tone, fontSize = 12.sp, fontWeight = FontWeight.Medium)
            failure.details.forEach { Text(it, color = tone, fontSize = 12.sp) }
        }
        if (failure.isAuthFailure && onOpenSettings != null) {
            TextButton(
                onClick = onOpenSettings,
                colors = ButtonDefaults.textButtonColors(contentColor = tone),
            ) {
                Text("去设置")
            }
        }
    }
}

/** 弹窗正文（含底部状态行）的统一高度上限：屏高 68%，夹在 220..420dp。 */
@Composable
internal fun dialogBodyMaxHeight(): Dp =
    (LocalWindowInfo.current.containerDpSize.height * 0.68f).coerceIn(220.dp, 420.dp)

/**
 * 紧凑正文：窗口矮（横屏、分屏）或字号放大到 1.3 倍以上时为 true。
 * 紧凑模式下行程区与车次区不再各自按份额滚动，而是和关注栏一起放进同一个纵向滚动区，
 * 底部状态行仍留在滚动区外固定可见 —— 极矮正文下不会出现零高度、也无法滚动到达的区域。
 * 只依据窗口配置判断（不看测量结果），所以首帧不需要下一帧回填高度，也不会先量一帧再修正。
 */
@Composable
internal fun compactDialogBody(): Boolean {
    val config = LocalConfiguration.current
    return LocalWindowInfo.current.containerDpSize.height < 700.dp || config.fontScale >= 1.3f
}

@Composable
internal fun Modifier.scrollableDialogBody(): Modifier {
    val scroll = rememberScrollState()
    val surface = MaterialTheme.colorScheme.surface
    val maxHeight = dialogBodyMaxHeight()
    return fillMaxWidth()
        .heightIn(max = maxHeight)
        .drawWithContent {
            drawContent()
            if (scroll.canScrollForward) {
                val fade = 16.dp.toPx().coerceAtMost(size.height)
                val top = size.height - fade
                drawRect(
                    brush = Brush.verticalGradient(listOf(surface.copy(alpha = 0f), surface), top, size.height),
                    topLeft = Offset(0f, top),
                    size = Size(size.width, fade),
                )
            }
        }
        .verticalScroll(scroll)
        .padding(bottom = 8.dp)
}
