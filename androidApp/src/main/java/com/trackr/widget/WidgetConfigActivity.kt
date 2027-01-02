package com.trackr.widget

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.trackr.core.data.repository.SettingsRepository
import com.trackr.core.designsystem.component.TrackrActionBar
import com.trackr.core.designsystem.component.TrackrActionButton
import com.trackr.core.designsystem.component.TrackrActionVariant
import com.trackr.core.designsystem.component.TrackrSettingsDivider
import com.trackr.core.designsystem.component.TrackrSettingsGroup
import com.trackr.core.designsystem.component.TrackrSettingsRow
import com.trackr.core.designsystem.component.TrackrSettingsTextField
import com.trackr.core.designsystem.component.TrackrSwitchRow
import com.trackr.core.designsystem.component.TrackrTopBar
import com.trackr.core.designsystem.component.TrackrTopBarNavigation
import com.trackr.core.designsystem.theme.TrackrTheme
import com.trackr.core.model.CustomColorThemeLibrary
import com.trackr.core.model.ThemeColors
import com.trackr.core.model.ThemeMode
import com.trackr.core.model.UiMode
import com.trackr.core.model.UxProfile
import kotlinx.coroutines.flow.MutableStateFlow
import org.koin.core.context.GlobalContext

/** 每个桌面小部件实例的配置页，复用应用主题与设计系统组件。 */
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
        val settings = GlobalContext.getOrNull()?.let { context ->
            try { context.get<SettingsRepository>() } catch (_: Exception) { null }
        }
        setContent {
            val fallbackUi = remember { MutableStateFlow(UiMode.Standard) }
            val fallbackMode = remember { MutableStateFlow(ThemeMode.System) }
            val fallbackColors = remember { MutableStateFlow(ThemeColors()) }
            val fallbackThemes = remember { MutableStateFlow(CustomColorThemeLibrary()) }
            val fallbackProfile = remember { MutableStateFlow(UxProfile.MaterialDefault) }
            val uiMode by (settings?.uiMode ?: fallbackUi).collectAsState()
            val themeMode by (settings?.themeMode ?: fallbackMode).collectAsState()
            val themeColors by (settings?.themeColors ?: fallbackColors).collectAsState()
            val customThemes by (settings?.customColorThemes ?: fallbackThemes).collectAsState()
            val uxProfile by (settings?.uxProfile ?: fallbackProfile).collectAsState()
            var config by remember { mutableStateOf(initial) }
            var showOrderDialog by remember { mutableStateOf(false) }
            var showAppearanceDialog by remember { mutableStateOf(false) }
            TrackrTheme(
                uiMode = uiMode,
                themeMode = themeMode,
                themeColors = themeColors,
                customColorTheme = customThemes.activeTheme,
                uxProfile = uxProfile,
            ) {
                WidgetConfigForm(
                    config = config,
                    onConfigChanged = { config = it },
                    onCancel = { finish() },
                    onOpenOrder = { showOrderDialog = true },
                    onOpenAppearance = { showAppearanceDialog = true },
                    onSave = {
                        store.save(widgetId, config)
                        BusStopWidgetWorker.schedulePeriodic(this@WidgetConfigActivity)
                        BusStopWidgetWorker.refreshNow(this@WidgetConfigActivity)
                        setResult(Activity.RESULT_OK, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId))
                        finish()
                    },
                )
                if (showOrderDialog) {
                    ChoiceDialog(
                        title = "收藏排序",
                        current = config.favoriteOrder,
                        options = listOf(
                            WidgetFavoriteOrder.SAVED to "收藏顺序",
                            WidgetFavoriteOrder.NEAREST to "最近到站优先",
                        ),
                        onDismiss = { showOrderDialog = false },
                        onChoose = { config = config.copy(favoriteOrder = it); showOrderDialog = false },
                    )
                }
                if (showAppearanceDialog) {
                    ChoiceDialog(
                        title = "外观",
                        current = config.appearance,
                        options = listOf(
                            WidgetAppearance.FOLLOW_APP to "跟随应用",
                            WidgetAppearance.LIGHT to "浅色",
                            WidgetAppearance.DARK to "深色",
                        ),
                        onDismiss = { showAppearanceDialog = false },
                        onChoose = { config = config.copy(appearance = it); showAppearanceDialog = false },
                    )
                }
            }
        }
    }
}

@Composable
private fun WidgetConfigForm(
    config: WidgetConfig,
    onConfigChanged: (WidgetConfig) -> Unit,
    onCancel: () -> Unit,
    onOpenOrder: () -> Unit,
    onOpenAppearance: () -> Unit,
    onSave: () -> Unit,
) {
    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            TrackrTopBar(
                title = "小部件设置",
                navigation = TrackrTopBarNavigation(contentDescription = "返回", onClick = onCancel),
                containerColor = MaterialTheme.colorScheme.surface,
            )
        },
        bottomBar = {
            TrackrActionBar(
                buttons = listOf(
                    TrackrActionButton(label = "取消", onClick = onCancel, variant = TrackrActionVariant.Text),
                    TrackrActionButton(label = "保存", onClick = onSave, variant = TrackrActionVariant.Primary, fillWidth = true),
                ),
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            Text(
                text = "自定义显示在桌面上的内容与刷新方式",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            TrackrSettingsGroup(title = "显示内容") {
                TrackrSwitchRow(
                    title = "显示收藏到站",
                    checked = config.showFavorites,
                    onCheckedChange = { onConfigChanged(config.copy(showFavorites = it)) },
                )
                TrackrSettingsDivider()
                TrackrSwitchRow(
                    title = "显示附近站点",
                    checked = config.showNearby,
                    onCheckedChange = { onConfigChanged(config.copy(showNearby = it)) },
                )
                TrackrSettingsDivider()
                TrackrSwitchRow(
                    title = "显示收藏路线",
                    checked = config.showRoutes,
                    onCheckedChange = { onConfigChanged(config.copy(showRoutes = it)) },
                )
            }
            TrackrSettingsGroup(title = "收藏与外观") {
                TrackrSwitchRow(
                    title = "仅显示当前城市收藏",
                    checked = config.favoritesCurrentCityOnly,
                    onCheckedChange = { onConfigChanged(config.copy(favoritesCurrentCityOnly = it)) },
                )
                TrackrSettingsDivider()
                TrackrSwitchRow(
                    title = "启用后台自动刷新",
                    checked = config.refreshEnabled,
                    onCheckedChange = { onConfigChanged(config.copy(refreshEnabled = it)) },
                )
                TrackrSettingsDivider()
                TrackrSettingsRow(
                    title = "收藏排序",
                    value = when (config.favoriteOrder) {
                        WidgetFavoriteOrder.SAVED -> "收藏顺序"
                        WidgetFavoriteOrder.NEAREST -> "最近到站优先"
                    },
                    onClick = onOpenOrder,
                )
                TrackrSettingsDivider()
                TrackrSettingsRow(
                    title = "外观",
                    value = when (config.appearance) {
                        WidgetAppearance.FOLLOW_APP -> "跟随应用"
                        WidgetAppearance.LIGHT -> "浅色"
                        WidgetAppearance.DARK -> "深色"
                    },
                    onClick = onOpenAppearance,
                )
                TrackrSettingsDivider()
                TrackrSwitchRow(
                    title = "显示进度条",
                    checked = config.showProgress,
                    onCheckedChange = { onConfigChanged(config.copy(showProgress = it)) },
                )
                TrackrSettingsDivider()
                TrackrSwitchRow(
                    title = "显示更新时间",
                    checked = config.showUpdatedAt,
                    onCheckedChange = { onConfigChanged(config.copy(showUpdatedAt = it)) },
                )
            }
            TrackrSettingsGroup(title = "显示数量") {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    TrackrSettingsTextField(
                        value = config.title,
                        onValueChange = { onConfigChanged(config.copy(title = it.take(12))) },
                        placeholder = "追客",
                        label = "标题",
                        singleLine = true,
                    )
                    TrackrSettingsTextField(
                        value = config.favoriteLimit.toString(),
                        onValueChange = { value ->
                            onConfigChanged(config.copy(favoriteLimit = value.filter(Char::isDigit).take(2).toIntOrNull() ?: 0))
                        },
                        placeholder = "0 自动",
                        label = "收藏显示数量（0 自动 / 1–6）",
                        singleLine = true,
                        keyboardType = KeyboardType.Number,
                    )
                    TrackrSettingsTextField(
                        value = config.nearbyCount.toString(),
                        onValueChange = { value ->
                            onConfigChanged(config.copy(nearbyCount = value.filter(Char::isDigit).take(1).toIntOrNull() ?: 0))
                        },
                        placeholder = "1",
                        label = "附近站点数量（0–2）",
                        singleLine = true,
                        keyboardType = KeyboardType.Number,
                    )
                    TrackrSettingsTextField(
                        value = config.routeCount.toString(),
                        onValueChange = { value ->
                            onConfigChanged(config.copy(routeCount = value.filter(Char::isDigit).take(1).toIntOrNull() ?: 0))
                        },
                        placeholder = "1",
                        label = "路线数量（0–2）",
                        singleLine = true,
                        keyboardType = KeyboardType.Number,
                    )
                }
            }
        }
    }
}

@Composable
private fun <T> ChoiceDialog(
    title: String,
    current: T,
    options: List<Pair<T, String>>,
    onDismiss: () -> Unit,
    onChoose: (T) -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        confirmButton = { TextButton(onClick = onDismiss) { Text("完成") } },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                options.forEach { (value, label) ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onChoose(value) }
                            .padding(vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = value == current, onClick = { onChoose(value) })
                        Text(label, modifier = Modifier.padding(start = 8.dp))
                    }
                }
            }
        },
    )
}
