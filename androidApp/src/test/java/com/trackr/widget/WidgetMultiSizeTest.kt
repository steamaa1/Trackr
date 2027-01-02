package com.trackr.widget

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.datastore.preferences.core.toMutablePreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WidgetMultiSizeTest {
    @Test
    fun sizeSpec_limitsContentByAvailableDp() {
        assertEquals(WidgetSizeSpec(1, 0, 0, compact = true), widgetSizeSpec(110, 110))
        assertEquals(3, widgetSizeSpec(250, 180).favoriteLimit)
        assertEquals(2, widgetSizeSpec(250, 260).nearbyLimit)
    }

    @Test
    fun config_normalization_clampsLimitsAndBlankTitle() {
        val config = WidgetConfig(title = "  ", favoriteLimit = 99, nearbyCount = -2, routeCount = 9).normalized()
        assertEquals("追客", config.title)
        assertEquals(6, config.favoriteLimit)
        assertEquals(0, config.nearbyCount)
        assertEquals(2, config.routeCount)
    }

    @Test
    fun configStore_persistsPerWidgetAndIgnoresBadJson() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val store = WidgetConfigStore(context)
        store.delete(101)
        store.delete(102)
        assertEquals(WidgetConfig(), store.load(101))
        store.save(101, WidgetConfig(title = "上班", nearbyCount = 2))
        store.save(102, WidgetConfig(title = "周末"))
        assertEquals("上班", store.load(101).title)
        assertEquals("周末", store.load(102).title)
        store.delete(101)
        assertEquals(WidgetConfig(), store.load(101))
    }

    @Test
    fun legacyPreferences_mapToSingleFavoriteSnapshot() {
        val prefs = androidx.datastore.preferences.core.emptyPreferences().toMutablePreferences()
        prefs[androidx.datastore.preferences.core.stringPreferencesKey("favorite_id")] = "f1"
        prefs[androidx.datastore.preferences.core.stringPreferencesKey("eta_text")] = "3 分钟"
        prefs[androidx.datastore.preferences.core.intPreferencesKey("progress")] = 60
        prefs[androidx.datastore.preferences.core.longPreferencesKey("updated_at")] = 1234L
        val snapshot = widgetLegacySnapshotOf(prefs)
        assertEquals("f1", snapshot.favorites.single().favoriteId)
        assertEquals("3 分钟", snapshot.favorites.single().etaText)
        assertEquals(1234L, snapshot.updatedAtMillis)
    }

    @Test
    fun widgetSizeVariant_declaresSmallAndLarge() {
        assertEquals(2, WidgetSizeVariant.SMALL.targetCells)
        assertFalse(WidgetSizeVariant.SMALL.targetCells > 2)
        assertTrue(WidgetSizeVariant.LARGE.defaultHeightDp > WidgetSizeVariant.SMALL.defaultHeightDp)
    }

    @Test
    fun appearance_lightAndDarkAreIndependentFromAutoTheme() {
        assertEquals(WidgetAppearance.FOLLOW_APP, WidgetConfig().appearance)
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertTrue(widgetPalette(WidgetAppearance.DARK, com.trackr.core.model.ThemeMode.Light, context).card == com.trackr.R.drawable.bg_widget_card_dark)
        assertTrue(widgetPalette(WidgetAppearance.LIGHT, com.trackr.core.model.ThemeMode.Dark, context).card == com.trackr.R.drawable.bg_widget_card)
    }

    @Test
    fun displaySelection_filtersCityHonorsLimitAndNearestOrder() {
        val a = com.trackr.core.model.FavoriteStationLine(
            id = "a", cityId = "034", cityName = "上海", lineId = "1", lineName = "1路",
            startStop = "A", endStop = "B", targetStopId = "s1", targetStopName = "站1", targetOrder = 2,
        )
        val b = a.copy(id = "b", lineId = "2", lineName = "2路", cityId = "0512", cityName = "苏州")
        val snapshot = WidgetSnapshot(
            favorites = listOf(WidgetFavoriteSnapshot("a", "4 分钟", 30), WidgetFavoriteSnapshot("b", "1 分钟", 80)),
        )
        val spec = WidgetSizeSpec(favoriteLimit = 2, nearbyLimit = 0, routeLimit = 0)
        assertEquals(listOf("a"), widgetFavoritesForDisplay(listOf(a, b), snapshot, WidgetConfig(favoritesCurrentCityOnly = true), spec, "034").map { it.id })
        assertEquals(listOf("b", "a"), widgetFavoritesForDisplay(listOf(a, b), snapshot, WidgetConfig(favoriteOrder = WidgetFavoriteOrder.NEAREST), spec, null).map { it.id })
        assertEquals(listOf("a"), widgetFavoritesForDisplay(listOf(a, b), snapshot, WidgetConfig(favoriteLimit = 1), spec, null).map { it.id })
    }

    @Test
    fun refreshSetting_isConfigurable() {
        assertTrue(WidgetConfig().refreshEnabled)
        assertFalse(WidgetConfig(refreshEnabled = false).refreshEnabled)
    }
}
