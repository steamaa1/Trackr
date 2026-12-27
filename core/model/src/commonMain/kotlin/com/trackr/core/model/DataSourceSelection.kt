package com.trackr.core.model

/**
 * 当前数据源在界面上的状态文案与是否可用。
 *
 * “我的”页、数据源页和备份摘要共用这一份判断，避免内置源、自建源和停用状态各写一套。
 */
data class DataSourceStatus(
    val label: String,
    val configured: Boolean,
    val builtIn: Boolean = false,
)

/** 地址里的主机名（https://a.b/c → a.b） */
fun protocolHostName(url: String): String =
    url.trim().substringAfter("://").substringBefore('/')

/** 自建源自身的展示名（不含当前是否在用） */
val CustomSourceConfig.displayLabel: String
    get() = when (mode) {
        CustomSourceMode.PROTOCOL_V1 -> protocolHostName(normalizedBaseUrl).ifBlank { "自建服务" }
        CustomSourceMode.LOCAL_RULE -> {
            val label = ruleName.trim().ifBlank { approvedHosts.firstOrNull().orEmpty() }
            if (label.isBlank()) "本地规则" else "规则：$label"
        }
    }

/** 当前选中的数据源；没有可用数据源时 configured = false */
fun dataSourceStatus(engineMode: EngineMode, customSource: CustomSourceConfig): DataSourceStatus =
    when (engineMode) {
        EngineMode.CHELAILE -> DataSourceStatus(label = EngineMode.CHELAILE.displayName, configured = true, builtIn = true)
        EngineMode.MYGOLBS -> DataSourceStatus(label = EngineMode.MYGOLBS.displayName, configured = true, builtIn = true)
        EngineMode.NONE -> DataSourceStatus(label = "未接入", configured = false)
        EngineMode.CUSTOM -> if (customSource.isConfigured) {
            DataSourceStatus(label = customSource.displayLabel, configured = true)
        } else {
            DataSourceStatus(label = "未接入", configured = false)
        }
    }
