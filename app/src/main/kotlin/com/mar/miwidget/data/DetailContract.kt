package com.mar.miwidget.data

/** 跨弹窗 / 通知 / 桌面小组件共享的 Intent 与 Glance Action 协议常量，消除 work/strip 对 ui.dialog 的反向依赖。 */
internal object DetailContract {
    const val ACTIVITY_CLASS = "com.mar.miwidget.ui.dialog.DetailActivity"
    const val MAIN_ACTIVITY_CLASS = "com.mar.miwidget.ui.MainActivity"
    const val EXTRA_PAGE = "page"

    const val EXTRA_OPEN_INTENT = "open_intent"
    const val EXTRA_TRIP_ID = "trip_id"
    const val EXTRA_SLOT_START = "slot_start"
    const val EXTRA_TRIP_REVISION = "trip_revision"
    const val EXTRA_TARGET = "target"
    const val EXTRA_NO_AUTOFETCH = "no_autofetch"
}
