package com.trackr.widget

import android.content.Context
import androidx.glance.appwidget.state.getAppWidgetState
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import org.koin.core.component.KoinComponent
import org.koin.core.component.get
import java.util.concurrent.TimeUnit

class BusStopWidgetWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params), KoinComponent {
    override suspend fun doWork(): Result {
        val context = applicationContext
        val updater = get<BusStopWidgetUpdater>()
        val ids = BusStopWidget.glanceIds(context)
        if (ids.isEmpty()) return Result.success()
        val forceRefresh = inputData.getBoolean(KEY_FORCE_REFRESH, false)
        val configStore = get<WidgetConfigStore>()
        val anyRefreshEnabled = ids.any { id ->
            try {
                configStore.load(androidx.glance.appwidget.GlanceAppWidgetManager(context).getAppWidgetId(id)).refreshEnabled
            } catch (_: Exception) { false }
        }
        if (!forceRefresh && !anyRefreshEnabled) return Result.success()
        val previous = mutableMapOf<androidx.glance.GlanceId, WidgetSnapshot>()
        for (id in ids) {
            previous[id] = try {
                widgetConfiguredSnapshot(
                    BusStopWidget().getAppWidgetState<androidx.datastore.preferences.core.Preferences>(context, id)
                )
            } catch (_: Exception) {
                WidgetSnapshot()
            }
        }
        val city = get<com.trackr.core.data.repository.SettingsRepository>().selectedCity.value
        val loc = get<com.trackr.core.data.repository.UserLocationStore>().userLocation.value
        val snapshot = updater.buildSnapshot(city, loc, previous.values.firstOrNull(), null)
        BusStopWidget.publishSnapshot(context, ids, snapshot)
        // 配置由每个实例的 UI 读取；这里只负责统一刷新一次共享快照。
        return Result.success()
    }

    companion object {
        private const val PERIODIC_WORK = "bus_stop_widget_periodic"
        private const val REFRESH_WORK = "bus_stop_widget_refresh"
        private const val PERIOD_MINUTES = 30L
        private const val KEY_FORCE_REFRESH = "force_refresh"

        fun schedulePeriodic(context: Context) {
            try {
                WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                    PERIODIC_WORK,
                    ExistingPeriodicWorkPolicy.KEEP,
                    PeriodicWorkRequestBuilder<BusStopWidgetWorker>(PERIOD_MINUTES, TimeUnit.MINUTES).build()
                )
            } catch (_: Exception) {}
        }

        fun refreshNow(context: Context) {
            try {
                WorkManager.getInstance(context).enqueueUniqueWork(
                    REFRESH_WORK,
                    ExistingWorkPolicy.REPLACE,
                    OneTimeWorkRequestBuilder<BusStopWidgetWorker>()
                        .setInputData(workDataOf(KEY_FORCE_REFRESH to true))
                        .build()
                )
            } catch (_: Exception) {}
        }

        fun cancelIfNoWidgets(context: Context) {
            if (BusStopWidget.glanceIds(context).isEmpty()) cancel(context)
        }

        fun cancel(context: Context) {
            try {
                val workManager = WorkManager.getInstance(context)
                workManager.cancelUniqueWork(PERIODIC_WORK)
                workManager.cancelUniqueWork(REFRESH_WORK)
            } catch (_: Exception) {}
        }
    }
}
