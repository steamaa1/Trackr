package com.trackr.widget

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.clickable
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.LinearProgressIndicator
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.updateAll
import androidx.glance.appwidget.state.updateAppWidgetState
import androidx.glance.background
import androidx.glance.currentState
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.state.GlanceStateDefinition
import androidx.glance.state.PreferencesGlanceStateDefinition
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import androidx.compose.ui.graphics.Color
import com.trackr.core.data.repository.SettingsRepository
import com.trackr.core.model.ThemeMode
import com.trackr.MainActivity
import com.trackr.R
import com.trackr.core.model.FavoriteStationLine
import com.trackr.core.model.displayLineName
import com.trackr.deeplink.DeepLinkIntents
import com.trackr.core.navigation.deeplink.DeepLinkUris
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.koin.core.component.KoinComponent
import org.koin.core.component.get
import java.text.SimpleDateFormat
import java.util.Date

private val widgetJson = Json { ignoreUnknownKeys = true; encodeDefaults = true }

/** 轻量调色板：Glance 不能读取 Compose 主题，这里只按应用深色模式和每个实例的外观选择。 */
data class WidgetPalette(
    val primary: ColorProvider,
    val secondary: ColorProvider,
    val tertiary: ColorProvider,
    val accent: ColorProvider,
    val card: Int,
)

private val LightWidgetPalette = WidgetPalette(
    primary = ColorProvider(Color(0xFF1D1B20)),
    secondary = ColorProvider(Color(0xFF49454F)),
    tertiary = ColorProvider(Color(0xFF79747E)),
    accent = ColorProvider(Color(0xFF006688)),
    card = R.drawable.bg_widget_card,
)

private val DarkWidgetPalette = WidgetPalette(
    primary = ColorProvider(Color(0xFFE6E1E5)),
    secondary = ColorProvider(Color(0xFFCAC4D0)),
    tertiary = ColorProvider(Color(0xFF938F99)),
    accent = ColorProvider(Color(0xFF7DD3FC)),
    card = R.drawable.bg_widget_card_dark,
)

internal fun widgetPalette(appearance: WidgetAppearance, appTheme: ThemeMode, context: Context): WidgetPalette {
    val dark = when (appearance) {
        WidgetAppearance.LIGHT -> false
        WidgetAppearance.DARK -> true
        WidgetAppearance.FOLLOW_APP -> when (appTheme) {
            ThemeMode.Light -> false
            ThemeMode.Dark -> true
            ThemeMode.System -> (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        }
    }
    return if (dark) DarkWidgetPalette else LightWidgetPalette
}

/**
 * 桌面多尺寸公交首页小部件。唯一的 provider / Glance 状态仍是旧 Preferences 文件，
 * 新版本把混合快照写入 string key，旧版本缺 key 时回落默认空快照。
 */
open class BusStopWidget : GlanceAppWidget(), KoinComponent {
    override val stateDefinition: GlanceStateDefinition<*> = PreferencesGlanceStateDefinition
    override val sizeMode: SizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val manager = GlanceAppWidgetManager(context)
        val widgetId = manager.getAppWidgetId(id)
        val config = try { get<WidgetConfigStore>().load(widgetId) } catch (_: Exception) { WidgetConfig() }
        val updater = get<BusStopWidgetUpdater>()
        val settings = get<SettingsRepository>()
        val appTheme = settings.themeMode.value
        val currentCityId = settings.selectedCity.value.cityId
        provideContent {
            val favoriteList = updater.favorites.collectAsState().value
            val preferences = currentState<Preferences>()
            val snapshot = preferences.configuredSnapshot()
            val configMessage = preferences[KEY_CONFIG_MESSAGE]
            val size = LocalSize.current
            val spec = widgetSizeSpec(size.width.value.toInt(), size.height.value.toInt())
            WidgetContent(
                context = context,
                palette = widgetPalette(config.appearance, appTheme, context),
                currentCityId = currentCityId,
                favorites = favoriteList,
                snapshot = snapshot,
                config = config,
                sizeSpec = spec,
                configurationMessage = configMessage,
            )
        }
    }

    companion object {
        private val KEY_SNAPSHOT = stringPreferencesKey("widget_snapshot_json")
        private val KEY_CONFIG_MESSAGE = stringPreferencesKey("widget_config_message")

        internal fun Preferences.toSnapshot(): WidgetSnapshot =
            this[KEY_SNAPSHOT]?.let { raw -> try { widgetJson.decodeFromString<WidgetSnapshot>(raw) } catch (_: Exception) { null } } ?: WidgetSnapshot()

        /** 旧版本 state 的三个 key -> 迁移到新快照；只用于升级后尚未刷新的短暂阶段。 */
        internal fun Preferences.legacySnapshot(): WidgetSnapshot {
            val favoriteId = this[stringPreferencesKey("favorite_id")] ?: return WidgetSnapshot()
            return WidgetSnapshot(
                favorites = listOf(
                    WidgetFavoriteSnapshot(
                        favoriteId = favoriteId,
                        etaText = this[stringPreferencesKey("eta_text")] ?: BusStopWidgetUpdater.ETA_LOADING,
                        progressPercent = this[androidx.datastore.preferences.core.intPreferencesKey("progress")] ?: 0,
                    )
                ),
                updatedAtMillis = this[androidx.datastore.preferences.core.longPreferencesKey("updated_at")] ?: 0L,
            )
        }

        internal fun Preferences.configuredSnapshot(): WidgetSnapshot {
            val current = toSnapshot()
            return if (current.favorites.isEmpty() && current.updatedAtMillis == 0L) legacySnapshot() else current
        }

        fun glanceIds(context: Context): List<GlanceId> =
            listOf(
                BusStopWidgetProvider::class.java,
                BusStopWidgetSmallProvider::class.java,
                BusStopWidgetLargeProvider::class.java,
            ).flatMap { provider ->
                AppWidgetManager.getInstance(context).getAppWidgetIds(ComponentName(context, provider))
                    .map { appWidgetId -> GlanceAppWidgetManager(context).getGlanceIdBy(appWidgetId) }
            }

        suspend fun publishSnapshot(context: Context, ids: List<GlanceId>, snapshot: WidgetSnapshot) {
            if (ids.isEmpty()) return
            val encoded = widgetJson.encodeToString(snapshot)
            ids.forEach { id ->
                updateAppWidgetState(context, id) { preferences -> preferences[KEY_SNAPSHOT] = encoded }
            }
            // 分别按三个 provider 重画，避免把不同尺寸入口都归到旧类导致状态映射错位。
            BusStopWidget().updateAll(context)
            BusStopWidgetSmall().updateAll(context)
            BusStopWidgetLarge().updateAll(context)
        }

        suspend fun publishSnapshot(context: Context, id: GlanceId, snapshot: WidgetSnapshot) = publishSnapshot(context, listOf(id), snapshot)

        /** 兼容旧测试/调用：单条 ETA 包装成新快照。 */
        suspend fun publishEta(context: Context, ids: List<GlanceId>, eta: BusStopWidgetEta) {
            publishSnapshot(context, ids, WidgetSnapshot(
                favorites = listOf(WidgetFavoriteSnapshot(eta.favoriteId, eta.etaText, eta.progressPercent)),
                updatedAtMillis = eta.updatedAtMillis,
                stale = eta.etaText == BusStopWidgetUpdater.ETA_TIMEOUT || eta.etaText == BusStopWidgetUpdater.ETA_NETWORK_ERROR,
            ))
        }
    }
}

class RefreshBusStopWidgetAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: androidx.glance.action.ActionParameters) {
        BusStopWidgetWorker.refreshNow(context)
    }
}

private const val ETA_LOADING = "查询中…"

@Composable
internal fun BusStopWidgetContent(
    favorite: FavoriteStationLine?,
    eta: BusStopWidgetEta?,
    nowMillis: Long = System.currentTimeMillis()
) {
    val context = LocalContext.current
    val mainIntent = if (favorite != null) {
        DeepLinkIntents.activityIntent(context, favorite.lineDetailLink())
    } else {
        Intent(context, MainActivity::class.java)
    }.apply {
        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
    }
    Box(
        modifier = GlanceModifier
            .fillMaxSize()
            .background(ImageProvider(R.drawable.bg_widget_card))
            .padding(14.dp)
            .clickable(actionStartActivity(mainIntent))
    ) {
        if (favorite == null) {
            EmptyContent()
        } else {
            val shown = eta?.takeIf { it.favoriteId == favorite.id }
            FavoriteContent(
                favorite = favorite,
                etaText = shown?.etaText ?: BusStopWidgetUpdater.ETA_LOADING,
                progressPercent = shown?.progressPercent ?: 0,
                updatedAtMillis = shown?.updatedAtMillis ?: nowMillis
            )
        }
    }
}

@Composable
private fun EmptyContent(palette: WidgetPalette = LightWidgetPalette) {
    Column(
        modifier = GlanceModifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = "车在路上 · 实时候车卡",
            style = TextStyle(color = palette.primary, fontSize = 15.sp, fontWeight = FontWeight.Bold)
        )
        Spacer(GlanceModifier.height(6.dp))
        Text(
            text = "暂无收藏的候车站，点击打开 App 添加",
            style = TextStyle(color = palette.tertiary, fontSize = 12.sp)
        )
    }
}

@Composable
private fun FavoriteContent(
    favorite: FavoriteStationLine,
    etaText: String,
    progressPercent: Int,
    updatedAtMillis: Long
) {
    Column(modifier = GlanceModifier.fillMaxSize()) {
        Row(modifier = GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(favorite.displayLineName, style = TextStyle(color = TextPrimary, fontSize = 20.sp, fontWeight = FontWeight.Bold))
            Spacer(GlanceModifier.width(6.dp))
            Text("${favorite.cityName} · ${favorite.source.displayName}", style = TextStyle(color = TextSecondary, fontSize = 11.sp))
            Spacer(GlanceModifier.defaultWeight())
            Text(
                SimpleDateFormat("HH:mm", LocalContext.current.resources.configuration.locales[0]).format(Date(updatedAtMillis)),
                style = TextStyle(color = TextTertiary, fontSize = 11.sp),
                modifier = GlanceModifier.padding(end = 6.dp)
            )
            Image(provider = ImageProvider(R.drawable.ic_widget_refresh), contentDescription = "刷新", modifier = GlanceModifier.size(26.dp).padding(4.dp).clickable(actionRunCallback<RefreshBusStopWidgetAction>()))
        }
        Row(modifier = GlanceModifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("开往 ${favorite.endStop}", style = TextStyle(color = TextSecondary, fontSize = 12.sp), maxLines = 1)
            Text(" · ", style = TextStyle(color = TextTertiary, fontSize = 12.sp))
            Text("候车站: ${favorite.targetStopName}", style = TextStyle(color = Accent, fontSize = 12.sp, fontWeight = FontWeight.Bold), maxLines = 1)
        }
        Text(etaText, style = TextStyle(color = Accent, fontSize = 17.sp, fontWeight = FontWeight.Bold), modifier = GlanceModifier.padding(top = 6.dp))
        Spacer(GlanceModifier.height(6.dp))
        LinearProgressIndicator(progress = progressPercent.coerceIn(0, 100) / 100f, modifier = GlanceModifier.fillMaxWidth().height(5.dp))
    }
}

/** 纯函数：按实例配置与尺寸筛选、排序收藏，方便单测且与 Glance UI 共用一份规则。 */
internal fun widgetFavoritesForDisplay(
    favorites: List<FavoriteStationLine>,
    snapshot: WidgetSnapshot,
    config: WidgetConfig,
    sizeSpec: WidgetSizeSpec,
    currentCityId: String?,
): List<FavoriteStationLine> {
    val normalized = config.normalized()
    val filtered = favorites.filter { favorite ->
        !normalized.favoritesCurrentCityOnly || currentCityId == null || favorite.cityId == currentCityId
    }
    val ordered = if (normalized.favoriteOrder == WidgetFavoriteOrder.NEAREST) {
        filtered.sortedByDescending { favorite ->
            snapshot.favorites.firstOrNull { it.favoriteId == favorite.id }?.progressPercent ?: -1
        }
    } else filtered
    val limit = sizeSpec.favoriteLimit.takeIf { normalized.favoriteLimit == 0 }
        ?: normalized.favoriteLimit.coerceAtMost(sizeSpec.favoriteLimit)
    return ordered.take(limit)
}

@Composable
internal fun WidgetContent(
    context: Context,
    favorites: List<FavoriteStationLine>,
    snapshot: WidgetSnapshot,
    config: WidgetConfig,
    sizeSpec: WidgetSizeSpec,
    configurationMessage: String? = null,
    nowMillis: Long = System.currentTimeMillis(),
    palette: WidgetPalette = LightWidgetPalette,
    currentCityId: String? = null,
) {
    val normalized = config.normalized()
    val shownFavorites = widgetFavoritesForDisplay(favorites, snapshot, config, sizeSpec, currentCityId)
    val favoriteSnapshots = shownFavorites.map { favorite ->
        favorite.id to snapshot.favorites.firstOrNull { it.favoriteId == favorite.id }
    }
    val mainIntent = if (favoriteSnapshots.isNotEmpty()) {
        DeepLinkIntents.activityIntent(context, shownFavorites.first().lineDetailLink())
    } else Intent(context, MainActivity::class.java)
    mainIntent.flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
    Box(
        modifier = GlanceModifier.fillMaxSize()
            .background(ImageProvider(palette.card))
            .padding(if (sizeSpec.compact) 9.dp else 14.dp)
            .clickable(actionStartActivity(mainIntent))
    ) {
        Column(modifier = GlanceModifier.fillMaxSize()) {
            TopBar(context, normalized.title, snapshot.updatedAtMillis, nowMillis, normalized.showUpdatedAt, configurationMessage, palette, snapshot.stale)
            if (normalized.showFavorites && shownFavorites.isNotEmpty()) {
                FavoriteRows(shownFavorites, favoriteSnapshots, normalized, sizeSpec, palette)
            }
            if (shownFavorites.isEmpty() && (!normalized.showNearby || snapshot.nearbyStops.isEmpty()) && (!normalized.showRoutes || snapshot.routes.isEmpty())) {
                EmptyContent(palette)
            }
            if (normalized.showNearby && sizeSpec.nearbyLimit > 0) {
                NearbyRows(snapshot.nearbyStops.take(minOf(normalized.nearbyCount, sizeSpec.nearbyLimit)), palette)
            }
            if (normalized.showRoutes && sizeSpec.routeLimit > 0) {
                RouteRows(snapshot.routes.take(minOf(normalized.routeCount, sizeSpec.routeLimit)), palette)
            }
        }
    }
}

@Composable
private fun TopBar(context: Context, title: String, updatedAtMillis: Long, nowMillis: Long, showUpdatedAt: Boolean, message: String?, palette: WidgetPalette, stale: Boolean) {
    Row(modifier = GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(text = title, style = TextStyle(color = palette.primary, fontSize = 16.sp, fontWeight = FontWeight.Bold), maxLines = 1)
        if (message != null) {
            Spacer(GlanceModifier.width(6.dp))
            Text(text = message, style = TextStyle(color = palette.accent, fontSize = 10.sp), maxLines = 1)
        }
        Spacer(GlanceModifier.defaultWeight())
        if (showUpdatedAt && (updatedAtMillis > 0 || stale)) {
            Text(
                text = when {
                    stale && updatedAtMillis > 0 -> "上次更新 " + SimpleDateFormat("HH:mm", context.resources.configuration.locales[0]).format(Date(updatedAtMillis))
                    stale -> "刷新失败"
                    updatedAtMillis > 0 -> SimpleDateFormat("HH:mm", context.resources.configuration.locales[0]).format(Date(updatedAtMillis))
                    else -> ""
                },
                style = TextStyle(color = palette.tertiary, fontSize = 10.sp),
                modifier = GlanceModifier.padding(end = 4.dp),
            )
        }
        Image(
            provider = ImageProvider(R.drawable.ic_widget_refresh),
            contentDescription = "刷新",
            modifier = GlanceModifier.size(24.dp).clickable(actionRunCallback<RefreshBusStopWidgetAction>()),
        )
    }
    Spacer(GlanceModifier.height(4.dp))
}

@Composable
private fun FavoriteRows(
    favorites: List<FavoriteStationLine>,
    snapshots: List<Pair<String, WidgetFavoriteSnapshot?>>,
    config: WidgetConfig,
    size: WidgetSizeSpec,
    palette: WidgetPalette,
) {
    Column {
        favorites.forEach { favorite ->
            val snapshot = snapshots.firstOrNull { it.first == favorite.id }?.second
            val eta = snapshot?.etaText ?: BusStopWidgetUpdater.ETA_LOADING
            val progress = snapshot?.progressPercent ?: 0
            val link = DeepLinkIntents.activityIntent(LocalContext.current, favorite.lineDetailLink()).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            Column(
                modifier = GlanceModifier.fillMaxWidth().padding(vertical = if (size.compact) 2.dp else 4.dp)
                    .clickable(actionStartActivity(link)),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(favorite.displayLineName, style = TextStyle(color = palette.primary, fontSize = if (size.compact) 14.sp else 16.sp, fontWeight = FontWeight.Bold), maxLines = 1)
                    Spacer(GlanceModifier.width(6.dp))
                    Text(eta, style = TextStyle(color = palette.accent, fontSize = if (size.compact) 12.sp else 14.sp, fontWeight = FontWeight.Bold), maxLines = 1)
                    Spacer(GlanceModifier.width(6.dp))
                    Text(favorite.targetStopName, style = TextStyle(color = palette.secondary, fontSize = 11.sp), maxLines = 1)
                }
                if (!size.compact) {
                    Text("开往 ${favorite.endStop}", style = TextStyle(color = palette.tertiary, fontSize = 10.sp), maxLines = 1)
                }
                if (config.showProgress && !size.compact) {
                    LinearProgressIndicator(
                        progress = progress.coerceIn(0, 100) / 100f,
                        modifier = GlanceModifier.fillMaxWidth().height(3.dp).padding(top = 3.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun NearbyRows(stops: List<WidgetNearbySnapshot>, palette: WidgetPalette) {
    if (stops.isEmpty()) return
    Column(modifier = GlanceModifier.padding(top = 5.dp)) {
        Text("附近站点", style = TextStyle(color = palette.tertiary, fontSize = 10.sp, fontWeight = FontWeight.Bold))
        stops.forEach { stop ->
            val link = DeepLinkIntents.activityIntent(LocalContext.current, DeepLinkUris.stop(stop.cityId, stop.stopId, stop.stopName)).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            Row(modifier = GlanceModifier.fillMaxWidth().padding(top = 2.dp).clickable(actionStartActivity(link)), verticalAlignment = Alignment.CenterVertically) {
                Text(stop.stopName, style = TextStyle(color = palette.secondary, fontSize = 11.sp), maxLines = 1)
                stop.distanceMeters?.let {
                    Spacer(GlanceModifier.width(4.dp))
                    Text("${it}m", style = TextStyle(color = palette.tertiary, fontSize = 10.sp), maxLines = 1)
                }
                Spacer(GlanceModifier.width(5.dp))
                stop.lines.take(1).forEach { line -> Text("${line.name} ${line.etaText}", style = TextStyle(color = palette.accent, fontSize = 10.sp), maxLines = 1) }
            }
        }
    }
}

@Composable
private fun RouteRows(routes: List<WidgetRouteSnapshot>, palette: WidgetPalette) {
    if (routes.isEmpty()) return
    Column(modifier = GlanceModifier.padding(top = 5.dp)) {
        Text("收藏路线", style = TextStyle(color = palette.tertiary, fontSize = 10.sp, fontWeight = FontWeight.Bold))
        routes.forEach { route ->
            val link = DeepLinkIntents.activityIntent(LocalContext.current, DeepLinkUris.route(route.routeId)).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            Row(modifier = GlanceModifier.fillMaxWidth().padding(top = 2.dp).clickable(actionStartActivity(link))) {
                Text(route.name, style = TextStyle(color = palette.secondary, fontSize = 11.sp, fontWeight = FontWeight.Bold), maxLines = 1)
                Spacer(GlanceModifier.width(5.dp))
                Text("${route.originStopName} → ${route.destinationStopName}", style = TextStyle(color = palette.tertiary, fontSize = 10.sp), maxLines = 1)
            }
        }
    }
}

private val TextPrimary = ColorProvider(Color(0xFF1D1B20))
private val TextSecondary = ColorProvider(Color(0xFF49454F))
private val TextTertiary = ColorProvider(Color(0xFF79747E))
private val Accent = ColorProvider(Color(0xFF006688))
