package com.mar.miwidget.ui

import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.mar.miwidget.config.ConfigRepository
import com.mar.miwidget.config.QuotaSettings
import com.mar.miwidget.config.TripConfig
import com.mar.miwidget.data.DetailContract
import com.mar.miwidget.debuglog.DebugLog
import com.mar.miwidget.retry.runSuspendCatching
import com.mar.miwidget.work.Experience
import kotlinx.coroutines.launch

// 配置入口：首页（导航卡片）→ 公交行程 / 额度接口 / 日志 三个平级二级页；行程 → 编辑页（删除在编辑页底部）。
// 个人工具，UI 从简：单 Activity + Compose，Material3 跟随系统深浅色；widget 仍纯 Glance。

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
        )
        DebugLog.init(filesDir)
        val repo = ConfigRepository.fromContext(this)
        val start = pageOf(intent) ?: Page.HOME
        setContent {
            // Scaffold / TopAppBar 各自处理系统栏，外层只处理键盘。
            Box(Modifier.fillMaxSize().imePadding()) {
                MiwidgetApp(repo, start, pageRequest.value)
            }
        }
    }

    /** 已在运行时被面板/弹窗再次拉起（带 page 参数）→ 写入请求状态，Compose 内直接跳页（不重建，singleTask 保证单实例）。 */
    private val pageRequest = mutableStateOf(PageRequest(0, null))

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        pageRequest.value = PageRequest(pageRequest.value.seq + 1, pageOf(intent) ?: Page.HOME)
    }

    private fun pageOf(intent: Intent?): Page? = when (intent?.getStringExtra(EXTRA_PAGE)) {
        PAGE_QUOTA_SETTINGS -> Page.QUOTA_SETTINGS
        PAGE_TRIPS -> Page.TRIPS
        else -> null
    }

    companion object {
        const val EXTRA_PAGE = DetailContract.EXTRA_PAGE
        const val PAGE_QUOTA_SETTINGS = "quota_settings"
        const val PAGE_TRIPS = "trips"
    }
}

private enum class Page { HOME, TRIPS, EDIT, LOG, QUOTA_SETTINGS }

/** 运行中被再次拉起时的跳页请求；[seq] 递增触发，0 = 初始（页面由 startPage 决定）。 */
private data class PageRequest(val seq: Int, val page: Page?)

@Composable
private fun MiwidgetApp(
    repo: ConfigRepository,
    startPage: Page,
    request: PageRequest,
) {
    MiwidgetTheme {
        var page by rememberSaveable { mutableStateOf(startPage) }
        var trips by remember { mutableStateOf<List<TripConfig>>(emptyList()) }
        var editing by remember { mutableStateOf<TripConfig?>(null) }
        val scope = rememberCoroutineScope()
        val context = LocalContext.current
        LaunchedEffect(Unit) { trips = runSuspendCatching { repo.trips() }.getOrElse { emptyList() } }
        LaunchedEffect(request.seq) { if (request.seq > 0) request.page?.let { page = it } }

        // 乱序防护：只接受最新一次 refresh 的结果；读失败弹 Toast，不回落默认覆盖。
        var refreshGen by remember { mutableIntStateOf(0) }
        fun refresh(
            onDone: (List<TripConfig>) -> Unit = {},
            block: suspend (ConfigRepository) -> List<TripConfig>,
        ) {
            val myGen = ++refreshGen
            scope.launch {
                val result = runSuspendCatching {
                    val list = block(repo)
                    Experience.reconcile(context)
                    list
                }
                if (myGen != refreshGen) return@launch
                result.onSuccess { trips = it; onDone(it) }
                    .onFailure {
                        DebugLog.log("MainActivity", "refresh failed: ${it.message}")
                        Toast.makeText(context, "操作失败：${it.message}", Toast.LENGTH_LONG).show()
                    }
            }
        }

        // 复制行程：由仓库返回实际新建的副本（并发删除下不再假设列表尾即为副本）
        fun duplicate(id: String) {
            var created: TripConfig? = null
            refresh(onDone = {
                val msg = created?.let { "已复制「${it.name}」" } ?: "原行程已不存在"
                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
            }) { r ->
                val res = r.duplicateWithResult(id)
                created = res.created
                res.trips
            }
        }

        when (page) {
            Page.HOME -> HomeScreen(
                tripCount = trips.size,
                onTrips = { page = Page.TRIPS },
                onQuota = { page = Page.QUOTA_SETTINGS },
                onLog = { page = Page.LOG },
            )
            Page.TRIPS -> {
                BackHandler { page = Page.HOME }
                TripListScreen(
                    trips = trips,
                    onBack = { page = Page.HOME },
                    onEdit = { editing = it; page = Page.EDIT },
                    onAdd = {
                        editing = TripConfig(
                            id = "trip-" + System.currentTimeMillis(),
                            name = "新行程", hour = 8, minute = 0,
                        )
                        page = Page.EDIT
                    },
                    onImport = { t -> refresh { r -> r.importTrip(t) } },
                    onDuplicate = { id -> duplicate(id) },
                )
            }
            Page.EDIT -> editing?.let { e ->
                BackHandler { page = Page.TRIPS }
                TripEditScreen(
                    trip = e,
                    exists = trips.any { it.id == e.id },
                    onBack = { page = Page.TRIPS },
                    onSave = { t -> refresh { r -> r.save(t) }; page = Page.TRIPS },
                    onDelete = { refresh { r -> r.delete(e.id) }; page = Page.TRIPS },
                    onDuplicate = { duplicate(e.id) },
                )
            } ?: run { page = Page.TRIPS }
            Page.LOG -> { BackHandler { page = Page.HOME }; LogScreen(onBack = { page = Page.HOME }) }
            Page.QUOTA_SETTINGS -> { BackHandler { page = Page.HOME }; QuotaSettingsScreen(onBack = { page = Page.HOME }) }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HomeScreen(
    tripCount: Int,
    onTrips: () -> Unit,
    onQuota: () -> Unit,
    onLog: () -> Unit,
) {
    val context = LocalContext.current
    var quotaStatus by remember { mutableStateOf(QuotaSettingsStatus.Loading) }
    LaunchedEffect(context) { quotaStatus = quotaSettingsStatus(QuotaSettings.readVersioned(context)) }
    Scaffold(topBar = { TopAppBar(title = { Text("MiWidget") }) }) { pad ->
        Column(
            Modifier.padding(pad).fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            NavCard("公交行程", if (tripCount == 0) "未配置" else "$tripCount 个行程", onTrips)
            NavCard("额度接口", quotaStatus.label, onQuota)
            NavCard("日志", "", onLog)
        }
    }
}

@Composable
private fun NavCard(title: String, status: String, onClick: () -> Unit) {
    Card(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 22.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(status, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.outline)
        }
    }
}
