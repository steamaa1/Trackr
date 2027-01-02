package com.trackr.widget

import com.trackr.core.data.repository.FavoritesRepository
import com.trackr.core.data.repository.RealtimeRepository
import com.trackr.core.domain.arrival.ArrivalState
import com.trackr.core.domain.arrival.ArrivalText
import com.trackr.core.model.BusLineDetail
import com.trackr.core.model.FavoriteStationLine
import com.trackr.core.model.NearbyStopLineStatus
import com.trackr.core.model.TransitCity
import com.trackr.core.model.displayLineName
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable

/** 旧版本单条收藏到站快照，保留用于 Glance state 迁移和测试兼容。 */
@Serializable
data class BusStopWidgetEta(
    val favoriteId: String,
    val etaText: String,
    val progressPercent: Int,
    val updatedAtMillis: Long
)

/** 一次刷新得到的收藏、附近站点、路线混合快照；每个 widget 实例保存自己的筛选结果。 */
@Serializable
data class WidgetSnapshot(
    val favorites: List<WidgetFavoriteSnapshot> = emptyList(),
    val nearbyStops: List<WidgetNearbySnapshot> = emptyList(),
    val routes: List<WidgetRouteSnapshot> = emptyList(),
    val updatedAtMillis: Long = 0L,
    val stale: Boolean = false,
)

@Serializable
data class WidgetFavoriteSnapshot(
    val favoriteId: String,
    val etaText: String,
    val progressPercent: Int,
)

@Serializable
data class WidgetNearbySnapshot(
    val cityId: String = "",
    val stopId: String = "",
    val stopName: String,
    val distanceMeters: Int?,
    val lines: List<WidgetNearbyLineSnapshot>,
)

@Serializable
data class WidgetNearbyLineSnapshot(
    val name: String,
    val etaText: String,
)

@Serializable
data class WidgetRouteSnapshot(
    val routeId: String,
    val name: String,
    val originStopName: String,
    val destinationStopName: String,
)

/**
 * 取数统一经过公寓仓库：收藏到站逐条查询，附近站点按当前城市+最近坐标查询，
 * 路线只缓存名称/方向，不伪造实时到站。所有请求沿用 [FETCH_TIMEOUT_MS]。
 */
class BusStopWidgetUpdater(
    private val favoritesRepository: FavoritesRepository,
    private val realtime: RealtimeRepository,
    private val selectedCity: () -> TransitCity? = { null },
    private val userLocation: () -> Pair<Double, Double>? = { null },
    private val nowMillis: () -> Long = System::currentTimeMillis,
    private val timeoutMillis: Long = FETCH_TIMEOUT_MS,
) {
    val favorites get() = favoritesRepository.favorites
    fun currentFavorite(): FavoriteStationLine? = favorites.value.firstOrNull()

    suspend fun refresh(
        instances: List<Int>,
        publish: suspend (List<Int>, BusStopWidgetEta) -> Unit,
    ) {
        if (instances.isEmpty()) return
        val favorite = currentFavorite() ?: return
        publish(instances, loading(favorite))
        val city = TransitCity(favorite.cityId, favorite.cityName, mygolbsCityCode = favorite.mygolbsCityCode.takeIf { it.isNotBlank() })
        val (text, progress) = try {
            val detail = withTimeoutOrNull(timeoutMillis) {
                realtime.getLineDetail(
                    city = city,
                    lineId = favorite.lineId,
                    targetOrder = favorite.targetOrder,
                    stationId = favorite.targetStopId,
                    source = favorite.source,
                    lineNameHint = favorite.displayLineName,
                    directionHint = favorite.direction,
                ).getOrNull()
            }
            widgetEtaOf(favorite, detail)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ETA_NETWORK_ERROR to 0
        }
        publish(instances, BusStopWidgetEta(favorite.id, text, progress, nowMillis()))
    }

    internal suspend fun buildSnapshot(
        city: TransitCity?,
        location: Pair<Double, Double>?,
        previous: WidgetSnapshot?,
        publish: (suspend (WidgetSnapshot) -> Unit)?,
    ): WidgetSnapshot {
        val favorites = favoritesRepository.favorites.value
        val routes = favoritesRepository.routes.value
        val favoriteSnapshots = favorites.map { favorite ->
            val textProgress = try {
                val detail = withTimeoutOrNull(timeoutMillis) {
                    realtime.getLineDetail(
                        city = TransitCity(favorite.cityId, favorite.cityName, mygolbsCityCode = favorite.mygolbsCityCode.takeIf { it.isNotBlank() }),
                        lineId = favorite.lineId,
                        targetOrder = favorite.targetOrder,
                        stationId = favorite.targetStopId,
                        source = favorite.source,
                        lineNameHint = favorite.displayLineName,
                        directionHint = favorite.direction,
                    ).getOrNull()
                }
                widgetEtaOf(favorite, detail)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                ETA_NETWORK_ERROR to 0
            }
            WidgetFavoriteSnapshot(favorite.id, textProgress.first, textProgress.second)
        }
        val nearby = if (city != null && location != null) {
            try {
                val result = withTimeoutOrNull(timeoutMillis) {
                    realtime.getNearbyStops(city, location.first, location.second, limit = 2).getOrNull()
                }
                result?.map { stop ->
                    WidgetNearbySnapshot(
                        cityId = city?.cityId.orEmpty(),
                        stopId = stop.stopId,
                        stopName = stop.name,
                        distanceMeters = stop.distanceMeters?.takeIf { it > 0 },
                        lines = stop.lines.take(2).map { line -> WidgetNearbyLineSnapshot(line.line.name, arrivalTextOf(line)) },
                    )
                }
            } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
        } else null
        val routeSnapshots = routes.map { route ->
            WidgetRouteSnapshot(route.id, route.name, route.originStopName, route.destinationStopName)
        }
        val now = nowMillis()
        val hadStale = favoriteSnapshots.any { it.etaText == ETA_TIMEOUT || it.etaText == ETA_NETWORK_ERROR }
        return WidgetSnapshot(
            favorites = favoriteSnapshots,
            nearbyStops = nearby ?: previous?.nearbyStops.orEmpty(),
            routes = routeSnapshots,
            updatedAtMillis = if (favoriteSnapshots.isNotEmpty() && !hadStale) now else previous?.updatedAtMillis ?: now,
            stale = favoriteSnapshots.any { it.etaText == ETA_TIMEOUT || it.etaText == ETA_NETWORK_ERROR },
        )
    }

    fun loading(favorite: FavoriteStationLine): BusStopWidgetEta =
        BusStopWidgetEta(favorite.id, ETA_LOADING, 0, nowMillis())

    companion object {
        const val FETCH_TIMEOUT_MS = 7_000L
        const val ETA_LOADING = "查询中…"
        const val ETA_TIMEOUT = "点击刷新同步数据"
        const val ETA_NETWORK_ERROR = "网络连接异常，点击刷新"
    }
}

internal fun widgetEtaOf(favorite: FavoriteStationLine, detail: BusLineDetail?): Pair<String, Int> {
    if (detail == null) return BusStopWidgetUpdater.ETA_TIMEOUT to 0
    val line = detail.line
    val state = ArrivalText.stateFor(
        targetOrder = favorite.targetOrder,
        buses = detail.buses,
        operatingState = detail.operatingState,
        startStop = line.startStop,
        firstTime = line.firstTime,
        lastTime = line.lastTime,
        nextDeparture = detail.nextDepartureFromStart,
        statusDescription = detail.statusDescription,
        now = ArrivalText.localTimeOf(detail.updatedAtMillis)
    )
    val text = ArrivalText.format(state).short
    val nearestBus = ArrivalText.nearestBus(favorite.targetOrder, detail.buses)
    val progress = when {
        state is ArrivalState.Arriving -> 100
        nearestBus == null -> 0
        favorite.targetOrder - nearestBus.order <= 0 -> 92
        else -> {
            val totalToTarget = favorite.targetOrder.coerceAtLeast(1)
            val currentSegment = (nearestBus.order - 1).coerceAtLeast(0) + nearestBus.segmentProgress
            ((currentSegment / totalToTarget) * 100).toInt().coerceIn(5, 95)
        }
    }
    return text to progress
}

private fun arrivalTextOf(line: com.trackr.core.model.NearbyStopLineStatus): String =
    line.statusText.ifBlank { line.preArrivalTime?.let { "约 $it 分钟" } ?: "等待到站" }
