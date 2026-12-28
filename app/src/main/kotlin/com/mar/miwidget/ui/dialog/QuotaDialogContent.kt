package com.mar.miwidget.ui.dialog

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.LaunchedEffect
import com.mar.miwidget.data.PanelStatus
import com.mar.miwidget.ui.Fmt
import com.mar.miwidget.ui.Ink
import com.mar.miwidget.ui.QuotaCardModel
import com.mar.miwidget.ui.QuotaDialogModel
import com.mar.miwidget.ui.QuotaScale

/**
 * 额度弹窗（体验重构 P3）：打开先显缓存（R4），完成回执（E3），整体刷新失败时保留旧值，
 * 全部停用 / 读取中各态分开（E7），颜色原因与桌面同源（E8）。滚动容器限高。
 * 画面全部来自 [QuotaDialogModel]（由 DialogProjection 推导）；本 composable 只排版、配色，
 * 不读 UiState、不调 Fetcher、不复制告警门限。
 */
@Composable
fun QuotaDialogContent(
    model: QuotaDialogModel,
    onRefresh: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val outline = MaterialTheme.colorScheme.outline
    Column(modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            // 回执徽章紧跟标题右侧、与标题同排：出现 / 消失都不改变头部高度，下方用量格不跳位；
            // 宽度不足时徽章先单行省略，标题与右侧时刻不被挤。
            Row(
                Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("订阅额度", fontSize = 17.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                model.receiptLine?.let {
                    QuotaBadge(
                        it, MaterialTheme.colorScheme.primary, fontSize = 11.sp,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                }
            }
            // 查询 / 上游时刻两行同格式，紧贴刷新按钮左侧。
            if (model.queryLine != null || model.upstreamLine != null) {
                Column(horizontalAlignment = Alignment.End) {
                    model.queryLine?.let { HeaderTime(it, outline) }
                    model.upstreamLine?.let { HeaderTime(it, outline) }
                }
                Spacer(Modifier.width(8.dp))
            }
            if (model.status != PanelStatus.Unconfigured) {
                RefreshButton(busy = model.busy, enabled = !model.reading, onClick = onRefresh)
            }
        }
        Spacer(Modifier.height(10.dp))
        model.failure?.let {
            FailureBanner(it, onOpenSettings)
            Spacer(Modifier.height(8.dp))
        }
        Column(
            Modifier.scrollableDialogBody(),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            when {
                model.status == PanelStatus.Unconfigured -> Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(bottom = 8.dp),
                ) {
                    Text("额度未配置", fontSize = 14.sp, color = ink(Ink.Amber))
                    Spacer(Modifier.weight(1f))
                    FilledTonalButton(onClick = onOpenSettings) { Text("去设置") }
                }
                model.reading -> ReadingPlaceholder()
                model.status == PanelStatus.Disabled -> Row(verticalAlignment = Alignment.CenterVertically) {
                    model.allDisabledLine?.let {
                        Text(it, fontSize = 13.sp, color = outline, modifier = Modifier.weight(1f))
                    }
                    FilledTonalButton(onClick = onOpenSettings) { Text("管理显示项") }
                }
                model.emptyLine != null -> Text(
                    model.emptyLine, fontSize = 13.sp, color = outline,
                    modifier = Modifier.padding(vertical = 12.dp),
                )
                else -> model.cards.forEach { card -> key(card.spec.id) { QuotaCard(card) } }
            }
        }
    }
}

/** 首读占位（X3/E7）：稳定骨架，不出现「未配置」；形状与真格一致（外框 + 内缩轨道）。 */
@Composable
private fun ReadingPlaceholder() {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        CardPlaceholder()
        CardPlaceholder()
    }
}

@Composable
private fun CardPlaceholder() {
    val outline = MaterialTheme.colorScheme.outline
    Box(
        Modifier.fillMaxWidth().height(CELL_HEIGHT)
            .border(1.dp, outline.copy(alpha = 0.35f), RoundedCornerShape(CELL_RADIUS))
            .padding(CELL_INSET),
    ) {
        Box(Modifier.fillMaxSize().background(outline.copy(alpha = 0.12f), RoundedCornerShape(CELL_RADIUS - CELL_INSET)))
    }
}

/** 格的几何（dp）：与 miscreen 紧凑格同一层级——外缘 1dp 结构边、2dp 流逝外框、白隙、内缩 4dp 的条体；
 *  整格 44dp（2026-11-30 用户裁定压缩，原 52dp / inset 5），让弹窗同屏多放一张卡。 */
private val CELL_HEIGHT = 44.dp
private val CELL_RADIUS = 12.dp
private val CELL_INSET = 4.dp
private val FRAME_STROKE = 2.dp
private val EDGE_STROKE = 1.dp
private val TICK_WIDTH = 3.dp
private val TICK_CORE = 1.dp

/** 用量填充 / 刻线的过渡时长：刷新后数值、宽度、颜色在 1s 内由旧值滑到新值。 */
private const val CELL_ANIM_MS = 1000

@Composable
private fun HeaderTime(text: String, color: Color) {
    Text(text, fontSize = 11.sp, lineHeight = 14.sp, color = color, maxLines = 1)
}

/** 回执徽章：宽度够时贴文字；被挤时单行省略，不换行、不撑高所在行。 */
@Composable
private fun QuotaBadge(text: String, color: Color, modifier: Modifier = Modifier, fontSize: TextUnit = 10.5.sp) {
    Text(
        text, fontSize = fontSize, fontWeight = FontWeight.Medium, color = color,
        maxLines = 1, overflow = TextOverflow.Ellipsis,
        modifier = modifier
            .background(color.copy(alpha = 0.12f), RoundedCornerShape(6.dp))
            .padding(horizontal = 6.dp, vertical = 2.dp),
    )
}

/** 格内文字的一对墨色：主文字（名称、数值）与次要文字（重置提示、展开指示）。 */
private data class CellInk(val primary: Color, val secondary: Color)

/**
 * 单张额度卡 = miscreen 式的「格」（学习 miscreen `QuotaCellView`，2026-11-29 用户裁定）：
 * 外框 2dp 按时间已过 % 取 [QuotaScale] 色标、上下刻线落在条体同一 0–100 标尺位置、外缘 1dp 结构边；
 * 条体 = 底色轨道 + 左→右已用 % 填充（同一色标）；文字骑在填充边界上——轨道侧主题墨色，填充侧配对前景
 * （同布局两层 Row，上层裁到填充边）。有详情的卡片可点击展开，详情一行（放不下时最多折成两行省略）
 * 落在格外的弹窗底面上；无详情的卡片不挂 clickable（不出现「已停用」语义）。
 */
@Composable
private fun QuotaCard(card: QuotaCardModel) {
    val expandable = !card.detailLine.isNullOrEmpty()
    var expanded by rememberSaveable { mutableStateOf(false) }
    Column(
        Modifier
            .fillMaxWidth()
            .animateContentSize()
            .then(if (expandable) Modifier.clickable(role = Role.Button) { expanded = !expanded } else Modifier)
            .semantics(mergeDescendants = true) {
                if (expandable) stateDescription = if (expanded) "已展开" else "已收起"
            },
    ) {
        QuotaCell(card, expanded)
        if (expanded) {
            val outline = MaterialTheme.colorScheme.outline
            card.detailLine?.takeIf { it.isNotEmpty() }?.let { line ->
                Spacer(Modifier.height(6.dp))
                Text(
                    Fmt.safe(line), fontSize = 11.sp, color = outline, lineHeight = 15.sp,
                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }
        }
    }
}

@Composable
private fun QuotaCell(card: QuotaCardModel, expanded: Boolean) {
    val dark = isSystemInDarkTheme()
    // 轨道 / 结构边 / 图形灰沿用 miscreen 的主题角色；填充与外框色标亮暗同值。
    val track = if (dark) Color(0xFF3A3A42) else Color(0xFFD9DDE5)
    val edge = if (dark) Color(0xFFB6BDCA) else Color(0xFF566176)
    val frame = card.frameArgb?.let(::Color) ?: if (dark) Color(0xFF8B929F) else Color(0xFF536075)
    val muted = card.ink == Ink.Secondary
    val onSurface = MaterialTheme.colorScheme.onSurface
    val outline = MaterialTheme.colorScheme.outline
    val error = ink(Ink.Red)

    // 单一动画源：宽度、颜色、数字都由 animPct 派生，刷新后一起从旧值滑到新值；打开时从 0 长出。
    val target = (card.valuePct ?: 0).toFloat()
    var go by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { go = true }
    val animPct by animateFloatAsState(
        if (go) target else 0f,
        tween(CELL_ANIM_MS, easing = FastOutSlowInEasing),
        label = "fill",
    )
    val elapsed by animateFloatAsState(
        if (go) (card.elapsedFraction ?: 0f) else 0f,
        tween(CELL_ANIM_MS, easing = FastOutSlowInEasing),
        label = "tick",
    )
    val used = (animPct / 100f).coerceIn(0f, 1f)
    // 旧值灰不随动画变色；正常读数的填充色按动画中的百分比查色标 / 在相邻表值间插值。
    val fill = card.fillArgb?.let { if (muted) Color(it) else Color(QuotaScale.usedFillColor(animPct)) }
    val fillInk = Color(QuotaScale.fillForegroundColor(animPct))
    val valueText = card.valuePct?.let { "${kotlin.math.round(animPct).toInt()}%" }

    Box(
        Modifier
            .fillMaxWidth()
            .height(CELL_HEIGHT)
            .drawWithContent {
                drawCell(used, elapsed, hasTick = card.frameArgb != null, track, edge, frame, fill)
                drawContent()
            },
    ) {
        val trackInk = CellInk(primary = if (muted) outline else onSurface, secondary = outline)
        CellText(card, expanded, trackInk, error, valueText, Modifier.fillMaxSize())
        if (fill != null) {
            // 填充侧：同一布局再画一遍，裁到填充边并换成配对前景；对无障碍隐藏，避免 TalkBack 读两遍。
            CellText(
                card, expanded, CellInk(fillInk, fillInk), error, valueText,
                Modifier
                    .fillMaxSize()
                    .clearAndSetSemantics { }
                    .drawWithContent {
                        clipRect(left = 0f, top = 0f, right = fillEdge(size.width, used), bottom = size.height) {
                            this@drawWithContent.drawContent()
                        }
                    },
            )
        }
    }
}

/** 填充右缘（px）：条体左缘 + 已用比例 × 条体宽，与刻线同一标尺。 */
private fun DrawScope.fillEdge(width: Float, used: Float): Float {
    val inset = CELL_INSET.toPx()
    return inset + (width - inset * 2f) * used
}

/**
 * 格的自绘，层序同 miscreen：流逝外框 → 结构边 → 刻线（鞘 + 芯，低于条体，只在框 / 白隙露出）→ 条体轨道
 * → 已用填充（裁在条体圆角内，左端圆、右缘平）。
 */
private fun DrawScope.drawCell(
    used: Float, elapsed: Float, hasTick: Boolean, track: Color, edge: Color, frame: Color, fill: Color?,
) {
    val w = size.width
    val h = size.height
    val inset = CELL_INSET.toPx()
    val bodyW = w - inset * 2f
    val bodyH = h - inset * 2f
    val radius = (CELL_RADIUS - CELL_INSET).toPx()
    // 1) 流逝外框：2dp 描边，中心线内缩 1dp
    drawRoundRect(
        frame, Offset(EDGE_STROKE.toPx(), EDGE_STROKE.toPx()),
        Size(w - EDGE_STROKE.toPx() * 2f, h - EDGE_STROKE.toPx() * 2f),
        CornerRadius((CELL_RADIUS - EDGE_STROKE).toPx()), style = Stroke(FRAME_STROKE.toPx()),
    )
    // 2) 结构边：1dp，中心线内缩 .5dp，后画以免被外框盖住
    val half = EDGE_STROKE.toPx() / 2f
    drawRoundRect(
        edge, Offset(half, half), Size(w - half * 2f, h - half * 2f),
        CornerRadius((CELL_RADIUS - EDGE_STROKE / 2).toPx()), style = Stroke(EDGE_STROKE.toPx()),
    )
    // 3) 刻线：3dp 深色鞘贯穿全高，芯 1dp 取外框色、上下内缩 1dp
    if (hasTick) {
        val x = inset + bodyW * elapsed.coerceIn(0f, 1f)
        val tickHalf = TICK_WIDTH.toPx() / 2f
        drawRect(edge, Offset(x - tickHalf, 0f), Size(TICK_WIDTH.toPx(), h))
        val coreHalf = TICK_CORE.toPx() / 2f
        drawRect(frame, Offset(x - coreHalf, TICK_CORE.toPx()), Size(TICK_CORE.toPx(), h - TICK_CORE.toPx() * 2f))
    }
    // 4) 条体：轨道 + 填充
    drawRoundRect(track, Offset(inset, inset), Size(bodyW, bodyH), CornerRadius(radius))
    if (fill != null && used > 0f) {
        clipRect(left = inset, top = inset, right = inset + bodyW * used.coerceIn(0f, 1f), bottom = inset + bodyH) {
            drawRoundRect(fill, Offset(inset, inset), Size(bodyW, bodyH), CornerRadius(radius))
        }
    }
}

/** 格内一行：基名 + 窗口键（左侧）｜错误短语 / 本次未提供 / 重置提示｜数值｜展开指示。两层墨色共用同一布局。 */
@Composable
private fun CellText(
    card: QuotaCardModel,
    expanded: Boolean,
    ink: CellInk,
    error: Color,
    valueText: String?,
    modifier: Modifier,
) {
    val expandable = !card.detailLine.isNullOrEmpty()
    Row(
        modifier.padding(start = 12.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        // 基名可省略，窗口键紧邻且固定保留，避免长名把「5h/1w」截掉后无法区分卡片。
        Row(
            Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(
                Fmt.safe(card.spec.base), fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = ink.primary,
                modifier = Modifier.weight(1f, fill = false),
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Text(Fmt.safe(card.spec.window), fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = ink.primary, maxLines = 1)
        }
        // 状态/重置提示紧邻数值：错误优先，其次缺项，最后是「n天 / 重置时刻」。
        card.errorText?.let {
            Text(it, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = error, maxLines = 1)
        } ?: card.missingLine?.let {
            Text(it, fontSize = 11.sp, color = ink.secondary, maxLines = 1)
        } ?: card.resetLine?.let {
            Text(it, fontSize = 11.sp, color = ink.secondary, maxLines = 1)
        }
        valueText?.let { scrolling ->
            Text(
                scrolling, fontSize = 18.sp, fontWeight = FontWeight.Bold, color = ink.primary,
                // 滚动中的数字不进无障碍语义树：TalkBack 只读终值（card.valueText），不逐帧播报。
                modifier = Modifier.clearAndSetSemantics { contentDescription = card.valueText.orEmpty() },
            )
        }
        if (expandable) {
            Icon(
                Icons.Filled.KeyboardArrowDown, contentDescription = null, tint = ink.secondary,
                modifier = Modifier.size(14.dp).rotate(if (expanded) 180f else 0f),
            )
        }
    }
}
