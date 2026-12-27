package com.trackr.core.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DataSourceSelectionTest {

    @Test
    fun storedModeFallsBackToBuiltInUnlessThereIsACustomSourceRecord() {
        assertEquals(EngineMode.CHELAILE, EngineMode.resolveStored(null, hasCustomSourceRecord = false))
        assertEquals(EngineMode.CHELAILE, EngineMode.resolveStored("CUSTOM", hasCustomSourceRecord = false))
        assertEquals(EngineMode.CHELAILE, EngineMode.resolveStored("UNKNOWN", hasCustomSourceRecord = false))
        assertEquals(EngineMode.CUSTOM, EngineMode.resolveStored(null, hasCustomSourceRecord = true))
        assertEquals(EngineMode.CUSTOM, EngineMode.resolveStored("CUSTOM", hasCustomSourceRecord = true))
        assertEquals(EngineMode.MYGOLBS, EngineMode.resolveStored("MYGOLBS", hasCustomSourceRecord = false))
        assertEquals(EngineMode.NONE, EngineMode.resolveStored("NONE", hasCustomSourceRecord = true))
    }

    @Test
    fun statusLabelCoversBuiltInCustomAndDisabled() {
        val rule = CustomSourceConfig(
            mode = CustomSourceMode.LOCAL_RULE,
            ruleJson = "{}",
            ruleName = "示例规则",
            ruleDigest = "d",
            approvedHostsCsv = "api.example.org",
            privacyConfirmed = true
        )
        val protocol = CustomSourceConfig(baseUrl = "https://bus.example.org/trackr")

        val chelaile = dataSourceStatus(EngineMode.CHELAILE, CustomSourceConfig())
        assertEquals("车来了", chelaile.label)
        assertTrue(chelaile.configured)
        assertTrue(chelaile.builtIn)

        assertEquals("掌上公交", dataSourceStatus(EngineMode.MYGOLBS, CustomSourceConfig()).label)
        assertEquals("规则：示例规则", dataSourceStatus(EngineMode.CUSTOM, rule).label)
        assertEquals("bus.example.org", dataSourceStatus(EngineMode.CUSTOM, protocol).label)

        val disabled = dataSourceStatus(EngineMode.NONE, protocol)
        assertEquals("未接入", disabled.label)
        assertFalse(disabled.configured)
        assertFalse(dataSourceStatus(EngineMode.CUSTOM, CustomSourceConfig()).configured)
    }
}
