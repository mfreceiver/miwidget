package com.mar.miwidget.app

import android.app.Application
import com.mar.miwidget.BuildConfig
import com.mar.miwidget.debuglog.DebugLog
import com.mar.miwidget.work.Experience
import com.mar.miwidget.work.RerenderScheduler

/**
 * 进程组合根：在任何组件（widget / receiver / DetailActivity / MainActivity）之前
 * 注入日志落盘目录，并绑定工作层对小组件刷新的回调，保持 `work` 不反向依赖 `ui`。
 */
class MiwidgetApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        DebugLog.init(filesDir)
        Experience.bindWidgetSignal { Widgets.signal(it) }
        RerenderScheduler.cancelLegacy(this)
        Experience.start(this)
        DebugLog.log("App", "process start pid=${android.os.Process.myPid()} v${BuildConfig.VERSION_NAME}")
    }
}
