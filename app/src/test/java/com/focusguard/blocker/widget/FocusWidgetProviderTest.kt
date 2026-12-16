package com.focusguard.blocker.widget

import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.view.View
import android.widget.Button
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.focusguard.blocker.BlockConfig
import com.focusguard.blocker.BlockRepo
import com.focusguard.blocker.R
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.LocalDateTime

/**
 * Runs the real widget provider, layout and click broadcasts on an Android 15 framework
 * (Robolectric). The Accessibility service is not enabled here, so the widget starts in
 * "Engine off", which is the correct first state on a fresh install.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FocusWidgetProviderTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val manager = AppWidgetManager.getInstance(context)
    private val repo = BlockRepo(context)
    private var widgetId = 0

    @Before
    fun setUp() {
        runBlocking { repo.update { BlockConfig(generalApps = listOf("com.example.social")) } }
        widgetId = shadowOf(manager).createWidget(FocusWidgetProvider::class.java, R.layout.widget_focus)
        renderAndWait()
    }

    private fun renderAndWait() = runBlocking { FocusWidgetProvider.renderAll(context) }

    private fun view(): View = shadowOf(manager).getViewFor(widgetId)
    private fun text(id: Int) = view().findViewById<TextView>(id).text.toString()

    /** Clicks a widget button the way the launcher does: by sending its PendingIntent. */
    private fun click(buttonId: Int) {
        val button = view().findViewById<Button>(buttonId)
        assertTrue("button must be clickable", button.performClick())
        // Deliver the broadcast to the provider, then let its async work finish.
        shadowOf(android.os.Looper.getMainLooper()).idle()
        val deadline = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < deadline) {
            shadowOf(android.os.Looper.getMainLooper()).idle()
            Thread.sleep(50)
        }
        renderAndWait()
    }

    @Test
    fun freshWidgetShowsEngineOffWithFocusAction() {
        assertEquals("Engine off", text(R.id.widget_headline))
        assertEquals("OFF", text(R.id.widget_badge))
        assertEquals("Focus 25 min", text(R.id.widget_primary))
        assertEquals(View.GONE, view().findViewById<View>(R.id.widget_timer).visibility)
    }

    @Test
    fun startFocusButtonStartsSessionAndShowsCountdown() {
        click(R.id.widget_primary)
        val config = runBlocking { repo.current() }
        assertTrue(config.isFocusActive(LocalDateTime.now()))
        assertEquals("Stop focus", text(R.id.widget_primary))
        assertEquals("+15 min", text(R.id.widget_secondary))
        assertEquals(View.VISIBLE, view().findViewById<View>(R.id.widget_timer).visibility)

        click(R.id.widget_secondary) // +15 min
        val extended = runBlocking { repo.current() }
        assertTrue(extended.focusUntilMillis - config.focusUntilMillis >= 15 * 60_000L)

        click(R.id.widget_primary) // Stop focus
        assertFalse(runBlocking { repo.current() }.isFocusActive(LocalDateTime.now()))
        assertEquals("Focus 25 min", text(R.id.widget_primary))
    }

    @Test
    fun pauseAndResumeToggleTheMasterSwitch() {
        click(R.id.widget_secondary) // Pause all
        assertFalse(runBlocking { repo.current() }.masterEnabled)
        assertEquals("Resume", text(R.id.widget_secondary))
        click(R.id.widget_secondary) // Resume
        assertTrue(runBlocking { repo.current() }.masterEnabled)
    }

    @Test
    fun widgetFollowsChangesMadeInTheApp() {
        runBlocking { repo.update { it.startFocus(LocalDateTime.now(), 50) } }
        renderAndWait()
        assertEquals("Stop focus", text(R.id.widget_primary))
        assertTrue(text(R.id.widget_next).startsWith("Ends "))
    }

    @Test
    fun enabledEngineShowsLiveStates() {
        android.provider.Settings.Secure.putString(
            context.contentResolver,
            android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            "${context.packageName}/com.focusguard.blocker.BlockAccessibilityService"
        )
        renderAndWait()
        assertEquals("Not blocking", text(R.id.widget_headline))
        assertEquals("IDLE", text(R.id.widget_badge))

        click(R.id.widget_primary) // Focus 25 min
        assertEquals("Focus", text(R.id.widget_headline))
        assertEquals("FOCUS", text(R.id.widget_badge))
        assertTrue(text(R.id.widget_detail).contains("1 app(s)"))

        click(R.id.widget_primary) // Stop focus
        runBlocking { repo.update { it.copy(generalEnabled = true) } }
        renderAndWait()
        assertEquals("Blocking", text(R.id.widget_headline))
        assertEquals("ON", text(R.id.widget_badge))
    }

    @Test
    fun unknownBroadcastIsIgnored() {
        FocusWidgetProvider().onReceive(context, Intent("com.example.SOMETHING"))
        renderAndWait()
        assertEquals("Engine off", text(R.id.widget_headline))
    }
}
