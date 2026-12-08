package org.liaocl.careeyes

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.liaocl.careeyes.data.AppSettings
import org.liaocl.careeyes.data.careEyesJson
import org.liaocl.careeyes.data.isLegacySettings

class SettingsMigrationTest {
    @Test
    fun storedSettingsWithoutOnboardingFlagCountAsLegacy() {
        assertTrue(isLegacySettings("""{"running":true,"notificationPermissionAsked":true}"""))
    }

    @Test
    fun storedSettingsWithOnboardingFlagAreNotLegacy() {
        assertFalse(isLegacySettings("""{"running":true,"onboardingCompleted":true}"""))
        assertFalse(isLegacySettings("""{"running":true,"onboardingCompleted":false}"""))
    }

    @Test
    fun blankOrMissingSettingsAreNotLegacy() {
        assertFalse(isLegacySettings(null))
        assertFalse(isLegacySettings(""))
    }

    @Test
    fun malformedSettingsAreNotLegacy() {
        assertFalse(isLegacySettings("not a json object"))
    }

    @Test
    fun storedSettingsWithoutEinkModeDefaultToOff() {
        val decoded = careEyesJson.decodeFromString(
            AppSettings.serializer(),
            """{"running":true,"onboardingCompleted":true}""",
        )
        assertFalse(decoded.einkMode)
    }

    @Test
    fun storedSettingsWithoutNewKeysDecodeWithDefaults() {
        val decoded = careEyesJson.decodeFromString(
            AppSettings.serializer(),
            """{"running":true,"onboardingCompleted":true,"selectedPresetId":"20-20-20"}""",
        )
        assertFalse(decoded.scheduleEnabled)
        assertTrue(decoded.pauseReminders)
        assertTrue(decoded.ambientTips)
        assertTrue(decoded.dailySummaryEnabled)
    }

    @Test
    fun normalizationClampsNightMinutes() {
        val normalized = AppSettings(nightStartMinute = -1, nightEndMinute = 2000).normalized()
        assertEquals(0, normalized.nightStartMinute)
        assertEquals(1439, normalized.nightEndMinute)
    }

    @Test
    fun unknownReminderStyleFallsBackToFullScreen() {
        assertEquals("FULL_SCREEN", AppSettings(reminderStyle = "bogus").normalized().reminderStyle)
    }

    @Test
    fun presetIdsMissingFromPresetsAreCleared() {
        val normalized = AppSettings(dayPresetId = "ghost", nightPresetId = "ghost").normalized()
        assertEquals("", normalized.dayPresetId)
        assertEquals("", normalized.nightPresetId)
    }
}
