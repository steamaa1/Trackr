package com.trackr.widget

import com.trackr.core.model.BusLineDirection
import com.trackr.core.model.FavoriteStationLine
import com.trackr.core.model.NearbyStop
import com.trackr.core.model.NearbyStopLineStatus
import com.trackr.core.model.TransitCity
import com.trackr.core.model.TransitGroup
import com.trackr.core.model.TransitLeg
import com.trackr.core.testing.FakeFavoritesRepository
import com.trackr.core.testing.FakeRealtimeRepository
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WidgetSnapshotTest {
    private val city = TransitCity(cityId = "034", cityName = "上海")
    private val favorite = FavoriteStationLine(
        id = "f1", cityId = "034", cityName = "上海", lineId = "71", lineName = "71路",
        startStop = "起点", endStop = "终点", targetStopId = "s5", targetStopName = "人民广场", targetOrder = 5,
    )
    private val route = TransitGroup(
        id = "r1", name = "上班通勤",
        legs = listOf(TransitLeg(legIndex = 0, fromStopName = "家", toStopName = "公司")),
    )
    private val nearby = NearbyStop(
        stopId = "near1", name = "附近站", distanceMeters = 180,
        lines = listOf(NearbyStopLineStatus(
            line = BusLineDirection(lineId = "l1", name = "1路", startStop = "A", endStop = "B"),
            targetOrder = 3, targetStopId = "s1", targetStopName = "附近站", statusText = "2 分钟后到",
        )),
    )

    @Test
    fun buildSnapshot_collectsFavoritesNearbyAndRoutes() = runTest {
        val realtime = FakeRealtimeRepository().apply {
            nearbyStopsResult = Result.success(listOf(nearby))
            lineDetailResult = Result.success(
                com.trackr.core.model.BusLineDetail(
                    line = BusLineDirection(lineId = "71", name = "71路", startStop = "起点", endStop = "终点"),
                    stops = emptyList(), buses = emptyList(), updatedAtMillis = 0L,
                )
            )
        }
        val updater = BusStopWidgetUpdater(
            favoritesRepository = FakeFavoritesRepository(initialFavorites = listOf(favorite), initialRoutes = listOf(route)),
            realtime = realtime,
            nowMillis = { 1000L },
        )
        val snapshot = updater.buildSnapshot(city, 31.2 to 121.4, previous = null, publish = null)
        assertEquals("f1", snapshot.favorites.single().favoriteId)
        assertEquals("附近站", snapshot.nearbyStops.single().stopName)
        assertEquals("1路", snapshot.nearbyStops.single().lines.single().name)
        assertEquals("上班通勤", snapshot.routes.single().name)
        assertEquals("家 → 公司", "${snapshot.routes.single().originStopName} → ${snapshot.routes.single().destinationStopName}")
        assertEquals(1000L, snapshot.updatedAtMillis)
        assertTrue(realtime.nearbyStopsCalls.isNotEmpty())
    }

    @Test
    fun nearbyFailure_preservesPreviousSnapshot() = runTest {
        val previous = WidgetSnapshot(nearbyStops = listOf(WidgetNearbySnapshot(stopId = "old", stopName = "旧站", distanceMeters = 50, lines = emptyList())), updatedAtMillis = 1234L)
        val realtime = FakeRealtimeRepository().apply { nearbyStopsResult = Result.failure(IllegalStateException("offline")) }
        val updater = BusStopWidgetUpdater(FakeFavoritesRepository(), realtime, nowMillis = { 2000L })
        val snapshot = updater.buildSnapshot(city, 31.2 to 121.4, previous, null)
        assertEquals(listOf("旧站"), snapshot.nearbyStops.map { it.stopName })
        assertFalse(snapshot.stale)
    }
}
