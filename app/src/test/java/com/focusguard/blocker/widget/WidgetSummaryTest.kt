package com.focusguard.blocker.widget

import com.focusguard.blocker.BlockConfig
import com.focusguard.blocker.Schedule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

class WidgetSummaryTest {
    private val app = "com.example.social"
    private val wednesdayNoon = LocalDateTime.of(2026, 10, 14, 12, 0)

    @Test
    fun engineOffIsReportedFirst() {
        val s = summarizeForWidget(BlockConfig(generalEnabled = true, generalApps = listOf(app)), false, wednesdayNoon)
        assertEquals(WidgetTone.ENGINE_OFF, s.tone)
        assertEquals(WidgetAction.START_FOCUS, s.primary)
    }

    @Test
    fun pausedOffersResume() {
        val s = summarizeForWidget(BlockConfig(masterEnabled = false), true, wednesdayNoon)
        assertEquals(WidgetTone.PAUSED, s.tone)
        assertEquals(WidgetAction.RESUME, s.secondary)
    }

    @Test
    fun focusShowsCountdownAndStopAndExtend() {
        val config = BlockConfig(generalApps = listOf(app)).startFocus(wednesdayNoon, 25)
        val s = summarizeForWidget(config, true, wednesdayNoon.plusMinutes(5))
        assertEquals(WidgetTone.FOCUS, s.tone)
        assertEquals(config.focusUntilMillis, s.focusEndMillis)
        assertEquals(WidgetAction.STOP_FOCUS, s.primary)
        assertEquals(WidgetAction.EXTEND_FOCUS, s.secondary)
        assertEquals("Ends 12:25", s.next)
        assertTrue(s.detail.contains("1 app(s)"))
    }

    @Test
    fun focusWithEmptyBlockListWarns() {
        val config = BlockConfig().startFocus(wednesdayNoon, 25)
        val s = summarizeForWidget(config, true, wednesdayNoon)
        assertTrue(s.detail.contains("empty"))
    }

    @Test
    fun generalBlockWithEmptyListIsNotShownAsBlocking() {
        val s = summarizeForWidget(BlockConfig(generalEnabled = true), true, wednesdayNoon)
        assertEquals(WidgetTone.IDLE, s.tone)
        assertTrue(s.detail.contains("empty"))
        // An empty allow-list blocks every eligible app, so it is active.
        val allow = BlockConfig(generalEnabled = true, generalAllowSelected = true)
        assertEquals(WidgetTone.ACTIVE, summarizeForWidget(allow, true, wednesdayNoon).tone)
    }

    @Test
    fun activeScheduleIsNamedWithItsEnd() {
        val config = BlockConfig(
            schedules = listOf(Schedule(id = 1, name = "Lunch", apps = listOf(app), startMinutes = 11 * 60, endMinutes = 13 * 60))
        )
        val s = summarizeForWidget(config, true, wednesdayNoon)
        assertEquals(WidgetTone.ACTIVE, s.tone)
        assertEquals("Lunch", s.detail)
        assertEquals("Changes 13:00", s.next)
        assertNull(s.focusEndMillis)
    }

    @Test
    fun idleShowsTheNextScheduleStart() {
        val config = BlockConfig(
            schedules = listOf(Schedule(id = 1, name = "Night", apps = listOf(app), startMinutes = 22 * 60, endMinutes = 6 * 60))
        )
        val s = summarizeForWidget(config, true, wednesdayNoon)
        assertEquals(WidgetTone.IDLE, s.tone)
        assertNotNull(s.next)
        assertEquals("Next: Night 22:00", s.next)
        assertEquals(WidgetAction.PAUSE, s.secondary)
    }
}
