package com.lofiq.core

import com.lofiq.core.theme.FestiveLogoOrnament
import com.lofiq.core.theme.FestiveParticleEffect
import com.lofiq.core.theme.FestivePreset
import com.lofiq.core.theme.FestiveWishWorker
import com.lofiq.core.theme.resolveFestiveThemeState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class FestiveThemeManagerTest {

    @Test
    fun `activates Christmas preset with Santa Hat and Snow automatically on Dec 25`() {
        val state = resolveFestiveThemeState(
            remoteMasterEnabled = true,
            remoteJson = "",
            today = LocalDate.of(2026, 12, 25)
        )

        assertTrue(state.isActive)
        assertEquals(FestivePreset.CHRISTMAS, state.preset)
        assertEquals(FestiveLogoOrnament.SANTA_HAT, state.logoOrnament)
        assertEquals(FestiveParticleEffect.SNOW, state.effect)
        assertEquals("christmas_2026", state.eventId)
    }

    @Test
    fun `activates New Year preset across Dec 31 to Jan 2 year boundary`() {
        val dec31 = resolveFestiveThemeState(true, "", LocalDate.of(2026, 12, 31))
        val jan01 = resolveFestiveThemeState(true, "", LocalDate.of(2027, 1, 1))

        assertTrue(dec31.isActive)
        assertEquals(FestivePreset.NEW_YEAR, dec31.preset)
        assertEquals("new_year_2027", dec31.eventId)

        assertTrue(jan01.isActive)
        assertEquals(FestivePreset.NEW_YEAR, jan01.preset)
        assertEquals("new_year_2027", jan01.eventId)
    }

    @Test
    fun `stays completely inactive outside holiday dates when Remote Config json is empty`() {
        val regularDay = resolveFestiveThemeState(
            remoteMasterEnabled = true,
            remoteJson = "",
            today = LocalDate.of(2026, 6, 15)
        )
        assertFalse(regularDay.isActive)
        assertEquals(FestivePreset.NONE, regularDay.preset)
    }

    @Test
    fun `respects Remote Config Eid and Onam JSON payloads within date window`() {
        val eidJson = """
            {
              "enabled": true,
              "id": "eid_2027",
              "preset": "eid",
              "title": "Eid Mubarak from LofiQ",
              "subtitle": "Warm peaceful tracks for tonight",
              "startDate": "2027-03-09",
              "endDate": "2027-03-11"
            }
        """.trimIndent()

        val activeEid = resolveFestiveThemeState(true, eidJson, LocalDate.of(2027, 3, 10))
        assertTrue(activeEid.isActive)
        assertEquals(FestivePreset.EID, activeEid.preset)
        assertEquals("Eid Mubarak from LofiQ", activeEid.title)
        assertEquals(FestiveLogoOrnament.CRESCENT, activeEid.logoOrnament)

        val outsideEid = resolveFestiveThemeState(true, eidJson, LocalDate.of(2027, 3, 12))
        assertFalse(outsideEid.isActive)
    }

    @Test
    fun `remote master kill switch and preset none disable festive UI cleanly`() {
        val masterOff = resolveFestiveThemeState(false, "", LocalDate.of(2026, 12, 25))
        assertFalse(masterOff.isActive)

        val jsonKill = """{"enabled": true, "preset": "none"}"""
        val killed = resolveFestiveThemeState(true, jsonKill, LocalDate.of(2026, 12, 25))
        assertFalse(killed.isActive)
    }

    @Test
    fun `New Year wish notification stays silent on Dec 31 and activates on Jan 1 with Happy New Year greeting`() {
        val dec31 = resolveFestiveThemeState(true, "", LocalDate.of(2026, 12, 31))
        assertTrue(dec31.isActive)
        assertFalse("New Year wish notification must wait until Jan 1", dec31.shouldSendWishNotification)

        val jan01 = resolveFestiveThemeState(true, "", LocalDate.of(2027, 1, 1))
        assertTrue(jan01.isActive)
        assertTrue("New Year wish notification must fire on Jan 1", jan01.shouldSendWishNotification)
        assertTrue(jan01.wishNotificationTitle.contains("Happy New Year 2027"))
        assertTrue(jan01.wishNotificationBody.contains("2027"))
    }

    @Test
    fun `upcoming holiday scheduler targets Jan 1 after Dec 25 and handles Remote Config custom wish overrides`() {
        assertEquals(
            LocalDate.of(2027, 1, 1),
            FestiveWishWorker.nextHolidayNotificationDate(LocalDate.of(2026, 12, 25))
        )

        val customJson = """
            {
              "enabled": true,
              "id": "new_year_custom_2027",
              "preset": "new_year",
              "startDate": "2027-01-01",
              "endDate": "2027-01-02",
              "sendNotification": true,
              "notificationTitle": "Happy New Year from LofiQ!",
              "notificationBody": "Start 2027 with lossless melodies."
            }
        """.trimIndent()
        val resolved = resolveFestiveThemeState(true, customJson, LocalDate.of(2027, 1, 1))
        assertTrue(resolved.shouldSendWishNotification)
        assertEquals("Happy New Year from LofiQ!", resolved.wishNotificationTitle)
        assertEquals("Start 2027 with lossless melodies.", resolved.wishNotificationBody)
    }
}
