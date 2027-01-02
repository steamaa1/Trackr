package com.trackr

import android.app.Activity
import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import com.trackr.core.data.repository.FavoritesRepository
import com.trackr.core.data.repository.SettingsRepository
import com.trackr.core.designsystem.theme.ThemeResolver
import com.trackr.core.model.IconPackStyle
import com.trackr.core.model.SystemThemeSeed
import com.trackr.core.model.ThemeColorSource
import com.trackr.core.model.ThemeColors
import com.trackr.core.model.ThemeSeed
import com.trackr.widget.BusStopWidgetProvider
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged

/** 追踪应用是否在前台；配置变更（如转屏、深浅色切换）期间保持前台状态，避免误触发后台动作。 */
internal class AppForegroundState : Application.ActivityLifecycleCallbacks {
    private var startedCount = 0
    private val _inForeground = MutableStateFlow(true)
    val inForeground: StateFlow<Boolean> = _inForeground.asStateFlow()

    override fun onActivityStarted(activity: Activity) {
        startedCount++
        _inForeground.value = true
    }

    override fun onActivityStopped(activity: Activity) {
        startedCount = (startedCount - 1).coerceAtLeast(0)
        if (startedCount == 0 && !activity.isChangingConfigurations) {
            _inForeground.value = false
        }
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
    override fun onActivityResumed(activity: Activity) = Unit
    override fun onActivityPaused(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
    override fun onActivityDestroyed(activity: Activity) = Unit
}

/**
 * 只切换桌面别名。通知、小组件、导入文件和快捷方式始终可直接打开 MainActivity。
 *
 * 不能在前台直接禁用当前活跃的 `activity-alias`：即使带 `DONT_KILL_APP`，
 * Android 仍会以 `disabled-package` 立即结束正通过该别名运行的 Activity（表现类似闪退）。
 * 因此只记录目标图标包，等应用退到后台时再切换。
 */
internal class LauncherIconSync(private val context: Context) {
    private val pm = context.packageManager

    private data class LauncherTarget(val component: ComponentName)

    private fun targetFor(pack: IconPackStyle, seed: ThemeSeed = ThemeSeed.Blue): LauncherTarget {
        val matrix = pack == IconPackStyle.PixelDotMatrix
        val suffix = if (seed == ThemeSeed.Blue) "" else seed.name.lowercase().replaceFirstChar { it.uppercase() }
        val name = when {
            matrix && suffix.isEmpty() -> "MatrixLauncher"
            matrix -> "Matrix_$suffix"
            suffix.isEmpty() -> "Launcher"
            else -> "Launcher_$suffix"
        }
        return LauncherTarget(ComponentName(context, "com.trackr.$name"))
    }

    private val allTargets = IconPackStyle.entries.flatMap { pack ->
        ThemeSeed.entries.map { seed -> targetFor(pack, seed) }
    }

    internal fun seedFor(colors: ThemeColors): ThemeSeed = when (colors.source) {
        ThemeColorSource.Preset -> colors.preset
        ThemeColorSource.Custom -> nearestLauncherSeed(colors.normalized().customRgb)
        ThemeColorSource.System -> {
            val rgb = systemAccentRgb(colors)
            if (rgb != null) nearestLauncherSeed(rgb) else colors.preset
        }
    }

    private fun systemAccentRgb(colors: ThemeColors): Int? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return null
        val seed = if (colors.followSystem) SystemThemeSeed.Primary else colors.systemSeed
        val res = when (seed) {
            SystemThemeSeed.Primary -> android.R.color.system_accent1_500
            SystemThemeSeed.Secondary -> android.R.color.system_accent2_500
            SystemThemeSeed.Tertiary -> android.R.color.system_accent3_500
        }
        return try { context.getColor(res) } catch (_: Exception) { null }
    }

    suspend fun observe(
        settings: SettingsRepository,
        favorites: FavoritesRepository,
        inForeground: StateFlow<Boolean>,
    ) {
        combine(
            settings.uiMode,
            settings.uxProfile,
            settings.themeColors,
            inForeground,
        ) { mode, profile, colors, foreground ->
            Triple(ThemeResolver.resolve(mode, profile).iconPack, seedFor(colors), foreground)
        }.collect { (pack, seed, foreground) ->
            if (foreground) return@collect
            try {
                if (applyIcon(pack, seed)) {
                    BusStopWidgetProvider.updateDynamicShortcuts(context, favorites.favorites.value)
                }
            } catch (e: RuntimeException) {
                Log.w("LauncherIconSync", "桌面图标切换失败", e)
            }
        }
    }

    fun applyIcon(pack: IconPackStyle, seed: ThemeSeed = ThemeSeed.Blue): Boolean {
        val target = targetFor(pack, seed)
        val changes = buildList {
            if (!isEnabled(target.component)) add(target.component to PackageManager.COMPONENT_ENABLED_STATE_ENABLED)
            allTargets.filter { it.component != target.component && isEnabled(it.component) }
                .forEach { add(it.component to PackageManager.COMPONENT_ENABLED_STATE_DISABLED) }
        }
        if (changes.isEmpty()) return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.setComponentEnabledSettings(changes.map { (component, state) ->
                PackageManager.ComponentEnabledSetting(component, state, PackageManager.DONT_KILL_APP)
            })
        } else {
            changes.forEach { (component, state) ->
                pm.setComponentEnabledSetting(component, state, PackageManager.DONT_KILL_APP)
            }
        }
        return true
    }

    private fun isEnabled(component: ComponentName): Boolean =
        when (pm.getComponentEnabledSetting(component)) {
            PackageManager.COMPONENT_ENABLED_STATE_DEFAULT -> component == ComponentName(context, "com.trackr.Launcher")
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> true
            else -> false
        }
}

/** 把系统动态色或用户自选色映射到最近的预置色板；启动器图标只能选固定资源。 */
internal fun nearestLauncherSeed(rgb: Int): ThemeSeed {
    val target = rgb and 0xFFFFFF
    return ThemeSeed.entries.minByOrNull { seed ->
        val red = ((seed.rgb shr 16) and 0xFF) - ((target shr 16) and 0xFF)
        val green = ((seed.rgb shr 8) and 0xFF) - ((target shr 8) and 0xFF)
        val blue = (seed.rgb and 0xFF) - (target and 0xFF)
        red * red + green * green + blue * blue
    } ?: ThemeSeed.Blue
}
