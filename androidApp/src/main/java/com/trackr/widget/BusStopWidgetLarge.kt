package com.trackr.widget

import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver

/** 大尺寸入口；可自由拉大到多行多列，也可缩小回 2×2。 */
class BusStopWidgetLarge : BusStopWidget()

class BusStopWidgetLargeProvider : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = BusStopWidgetLarge()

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
