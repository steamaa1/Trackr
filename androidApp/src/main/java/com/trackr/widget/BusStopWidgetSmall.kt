package com.trackr.widget

import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver

/** 2×2 入口；实际布局会按桌面当前位置继续响应式缩放。 */
class BusStopWidgetSmall : BusStopWidget()

class BusStopWidgetSmallProvider : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = BusStopWidgetSmall()

    override fun onUpdate(context: android.content.Context, appWidgetManager: android.appwidget.AppWidgetManager, appWidgetIds: IntArray) {
        super.onUpdate(context, appWidgetManager, appWidgetIds)
        BusStopWidgetWorker.schedulePeriodic(context)
        BusStopWidgetWorker.refreshNow(context)
    }

    override fun onDisabled(context: android.content.Context) {
        super.onDisabled(context)
        BusStopWidgetWorker.cancelIfNoWidgets(context)
    }
}
