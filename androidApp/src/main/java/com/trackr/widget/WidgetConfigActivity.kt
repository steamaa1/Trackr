package com.trackr.widget

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp

/** 每个桌面小部件实例的配置页，普通 Activity 只做表单，业务逻辑都在 WidgetConfig 与 Store。 */
class WidgetConfigActivity : ComponentActivity() {
    private var widgetId: Int = AppWidgetManager.INVALID_APPWIDGET_ID

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        widgetId = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        if (widgetId == AppWidgetManager.INVALID_APPWIDGET_ID) {
            setResult(Activity.RESULT_CANCELED)
            finish()
            return
        }
        val store = WidgetConfigStore(this)
        val initial = store.load(widgetId)
        setContent {
            var config by remember { mutableStateOf(initial) }
            WidgetConfigForm(
                config = config,
                onConfigChanged = { config = it },
                onCancel = { finish() },
                onSave = {
                    store.save(widgetId, config)
                    BusStopWidgetWorker.schedulePeriodic(this@WidgetConfigActivity)
                    BusStopWidgetWorker.refreshNow(this@WidgetConfigActivity)
                    setResult(Activity.RESULT_OK, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId))
                    finish()
                },
            )
        }
    }
}

@androidx.compose.runtime.Composable
private fun WidgetConfigForm(
    config: WidgetConfig,
    onConfigChanged: (WidgetConfig) -> Unit,
    onCancel: () -> Unit,
    onSave: () -> Unit,
) {
    androidx.compose.material3.Surface(modifier = Modifier.padding(20.dp)) {
        Column(modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("小部件设置", style = androidx.compose.material3.MaterialTheme.typography.headlineSmall)
            OutlinedTextField(
                value = config.title,
                onValueChange = { onConfigChanged(config.copy(title = it.take(12))) },
                label = { Text("标题") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            formSwitch("显示收藏到站", config.showFavorites) { onConfigChanged(config.copy(showFavorites = it)) }
            formSwitch("显示附近站点", config.showNearby) { onConfigChanged(config.copy(showNearby = it)) }
            formSwitch("显示收藏路线", config.showRoutes) { onConfigChanged(config.copy(showRoutes = it)) }
            formSwitch("仅显示当前城市收藏", config.favoritesCurrentCityOnly) { onConfigChanged(config.copy(favoritesCurrentCityOnly = it)) }
            formSwitch("启用后台自动刷新", config.refreshEnabled) { onConfigChanged(config.copy(refreshEnabled = it)) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("收藏排序", modifier = Modifier.weight(1f))
                Button(onClick = {
                    onConfigChanged(config.copy(favoriteOrder = if (config.favoriteOrder == WidgetFavoriteOrder.SAVED) WidgetFavoriteOrder.NEAREST else WidgetFavoriteOrder.SAVED))
                }) { Text(if (config.favoriteOrder == WidgetFavoriteOrder.SAVED) "收藏顺序" else "最近到站优先") }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("外观", modifier = Modifier.weight(1f))
                Button(onClick = {
                    val next = when (config.appearance) {
                        WidgetAppearance.FOLLOW_APP -> WidgetAppearance.LIGHT
                        WidgetAppearance.LIGHT -> WidgetAppearance.DARK
                        WidgetAppearance.DARK -> WidgetAppearance.FOLLOW_APP
                    }
                    onConfigChanged(config.copy(appearance = next))
                }) { Text(when (config.appearance) {
                    WidgetAppearance.FOLLOW_APP -> "跟随应用"
                    WidgetAppearance.LIGHT -> "浅色"
                    WidgetAppearance.DARK -> "深色"
                }) }
            }
            formSwitch("显示进度条", config.showProgress) { onConfigChanged(config.copy(showProgress = it)) }
            formSwitch("显示更新时间", config.showUpdatedAt) { onConfigChanged(config.copy(showUpdatedAt = it)) }
            numberField("收藏显示数量（0 自动 / 1–6）", config.favoriteLimit) { onConfigChanged(config.copy(favoriteLimit = it)) }
            numberField("附近站点数量（0–2）", config.nearbyCount) { onConfigChanged(config.copy(nearbyCount = it)) }
            numberField("路线数量（0–2）", config.routeCount) { onConfigChanged(config.copy(routeCount = it)) }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                Button(onClick = onCancel) { Text("取消") }
                Button(onClick = onSave) { Text("保存") }
            }
        }
    }
}

@androidx.compose.runtime.Composable
private fun formSwitch(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@androidx.compose.runtime.Composable
private fun numberField(label: String, value: Int, onChange: (Int) -> Unit) {
    OutlinedTextField(
        value = value.toString(),
        onValueChange = { onChange(it.filter(Char::isDigit).toIntOrNull() ?: 0) },
        label = { Text(label) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        modifier = Modifier.fillMaxWidth(),
    )
}
