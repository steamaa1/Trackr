package com.trackr.widget

import kotlinx.serialization.Serializable

@Serializable
enum class WidgetFavoriteOrder { SAVED, NEAREST }

@Serializable
enum class WidgetAppearance { FOLLOW_APP, LIGHT, DARK }

/** Per-instance configuration. Version 1 only adds fields; old missing fields are filled by defaults. */
@Serializable
data class WidgetConfig(
    val version: Int = 1,
    val title: String = "追客",
    val showFavorites: Boolean = true,
    val showNearby: Boolean = true,
    val showRoutes: Boolean = true,
    val favoritesCurrentCityOnly: Boolean = false,
    /** 0 means automatic according to widget size. */
    val favoriteLimit: Int = 0,
    val favoriteOrder: WidgetFavoriteOrder = WidgetFavoriteOrder.SAVED,
    val nearbyCount: Int = 1,
    val routeCount: Int = 1,
    val showProgress: Boolean = true,
    val showUpdatedAt: Boolean = true,
    val appearance: WidgetAppearance = WidgetAppearance.FOLLOW_APP,
    /** 关掉后周期任务不取数，手动刷新按钮仍可用。 */
    val refreshEnabled: Boolean = true,
) {
    fun normalized(): WidgetConfig = copy(
        title = title.trim().take(12).ifBlank { "追客" },
        favoriteLimit = favoriteLimit.coerceIn(0, 6),
        nearbyCount = nearbyCount.coerceIn(0, 2),
        routeCount = routeCount.coerceIn(0, 2),
    )
}

/** Widget content limits determined from the current size. */
data class WidgetSizeSpec(
    val favoriteLimit: Int,
    val nearbyLimit: Int,
    val routeLimit: Int,
    val compact: Boolean = false,
)

fun widgetSizeSpec(widthDp: Int, heightDp: Int): WidgetSizeSpec = when {
    widthDp <= 220 && heightDp <= 160 -> WidgetSizeSpec(favoriteLimit = 1, nearbyLimit = 0, routeLimit = 0, compact = true)
    widthDp <= 220 -> WidgetSizeSpec(favoriteLimit = 1, nearbyLimit = 0, routeLimit = 1, compact = true)
    heightDp <= 150 -> WidgetSizeSpec(favoriteLimit = 2, nearbyLimit = 0, routeLimit = 0)
    heightDp <= 230 -> WidgetSizeSpec(favoriteLimit = 3, nearbyLimit = 1, routeLimit = 1)
    else -> WidgetSizeSpec(favoriteLimit = 4, nearbyLimit = 2, routeLimit = 2)
}

/** Provider/default sizes used in XML and runtime breakpoints. */
enum class WidgetSizeVariant(val targetCells: Int, val defaultWidthDp: Int, val defaultHeightDp: Int) {
    SMALL(2, 110, 110),
    MEDIUM(2, 250, 110),
    LARGE(4, 250, 250),
}
