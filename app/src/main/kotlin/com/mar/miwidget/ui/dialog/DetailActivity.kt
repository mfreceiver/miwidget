package com.mar.miwidget.ui.dialog

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.os.BundleCompat
import com.mar.miwidget.BuildConfig
import com.mar.miwidget.data.OpenIntent
import com.mar.miwidget.data.ProjectionInput
import com.mar.miwidget.data.ResourceKey
import com.mar.miwidget.data.Target
import com.mar.miwidget.ui.MiwidgetTheme
import com.mar.miwidget.work.Experience
import com.mar.miwidget.work.RequestCoordinator
import kotlinx.coroutines.flow.Flow

/** 可注入的请求协调器（测试用记录型假协调器；默认 [Experience]）。 */
val LocalRequestCoordinator = compositionLocalOf<RequestCoordinator> { Experience }

/** 可注入的输入流来源（测试可替换为固定 fixture；默认 [Experience.inputs]）。 */
val LocalInputsFlow = compositionLocalOf<(Context) -> Flow<ProjectionInput>> { Experience::inputs }

/**
 * 详情弹窗（体验重构 P3）：透明 Dialog 主题 Activity，居中卡片。
 * UI 内容委托 [DetailScreen]。
 */
class DetailActivity : ComponentActivity() {

    /** 每次回到前台 +1：弹窗据此同步当前时刻。 */
    private val resumeTick = mutableIntStateOf(0)

    private var foreground by mutableStateOf(false)
    private var launchId by mutableIntStateOf(0)

    override fun onResume() {
        super.onResume()
        foreground = true
        resumeTick.intValue++
    }

    override fun onPause() {
        foreground = false
        super.onPause()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        launchId = savedInstanceState?.getInt(STATE_LAUNCH_ID) ?: 0
        savedInstanceState?.let { BundleCompat.getParcelable(it, STATE_LAUNCH_INTENT, Intent::class.java) }
            ?.let(::setIntent)
        setContent {
            DialogTheme {
                key(launchId) {
                    val launch = remember { readLaunch(intent) }
                    DetailScreen(
                        launch.target,
                        launch.openIntent,
                        launch.desktopKey,
                        launch.tripId,
                        foreground,
                        resumeTick.intValue,
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        launchId++
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(STATE_LAUNCH_ID, launchId)
        outState.putParcelable(STATE_LAUNCH_INTENT, intent)
    }

    private fun readLaunch(intent: Intent): Launch {
        val target = DialogActions.parseTarget(intent.getStringExtra(DialogActions.EXTRA_TARGET)) ?: Target.QUOTA
        val openIntent = DialogActions.parseOpenIntent(
            openIntent = intent.getStringExtra(DialogActions.EXTRA_OPEN_INTENT),
            noAutofetch = intent.getBooleanExtra(NoAutofetchKey.name, false),
        )
        val tripId = intent.getStringExtra(DialogActions.EXTRA_TRIP_ID)
        val desktopKey = DialogActions.parseRetrySelection(
            tripId = tripId,
            slotStart = intent.getLongExtra(DialogActions.EXTRA_SLOT_START, -1L).takeIf { it >= 0L },
            revision = intent.getLongExtra(DialogActions.EXTRA_TRIP_REVISION, -1L).takeIf { it >= 0L },
        )
        if (BuildConfig.DEBUG) {
            Log.d("DetailActivity", "open target=$target intent=$openIntent desktopKey=$desktopKey tripId=$tripId")
        }
        return Launch(target, openIntent, desktopKey, tripId?.takeIf { it.isNotBlank() && desktopKey == null })
    }

    private data class Launch(
        val target: Target,
        val openIntent: OpenIntent,
        val desktopKey: ResourceKey.Bus?,
        val tripId: String? = null,
    )

    private companion object {
        const val STATE_LAUNCH_ID = "detail_launch_id"
        const val STATE_LAUNCH_INTENT = "detail_launch_intent"
    }
}

/** 弹窗主题：跟随系统深浅色，卡面/文字色对齐 widget Palette。 */
@Composable
fun DialogTheme(content: @Composable () -> Unit) = MiwidgetTheme(content)
