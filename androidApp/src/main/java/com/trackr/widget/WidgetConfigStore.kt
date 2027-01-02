package com.trackr.widget

import android.content.Context
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private val widgetConfigJson = Json { ignoreUnknownKeys = true; encodeDefaults = true }

/** 每个桌面实例一条 JSON；放在独立 sharedpref 文件里，不参与备份，也不影响主设置。 */
class WidgetConfigStore(context: Context) {
    private val prefs = (context.applicationContext ?: context).getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun load(id: Int): WidgetConfig {
        val raw = prefs.getString(key(id), null) ?: return WidgetConfig()
        return try { widgetConfigJson.decodeFromString<WidgetConfig>(raw).normalized() } catch (_: Exception) { WidgetConfig() }
    }

    fun save(id: Int, config: WidgetConfig) {
        prefs.edit().putString(key(id), widgetConfigJson.encodeToString(config.normalized())).apply()
    }

    fun delete(id: Int) {
        prefs.edit().remove(key(id)).apply()
    }

    private fun key(id: Int): String = "widget_config_$id"

    private companion object { const val PREFS_NAME = "widget_config" }
}
