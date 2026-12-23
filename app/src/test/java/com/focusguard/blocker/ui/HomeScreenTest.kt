package com.focusguard.blocker.ui

import android.app.Application
import android.provider.Settings
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.focusguard.blocker.BlockConfig
import com.focusguard.blocker.BlockRepo
import com.focusguard.blocker.MainActivity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSettings
import java.time.LocalDateTime

/** Runs the real activity: the Accessibility notice and the paused-session text. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class HomeScreenTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val repo = BlockRepo(app)

    @Before
    fun setUp() = runBlocking { repo.update { BlockConfig() } }

    private fun waitForText(text: String) = compose.waitUntil(5_000) {
        compose.onAllNodes(androidx.compose.ui.test.hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()
    }

    @Test
    fun settingsOpenOnlyAfterTheUserAgrees() {
        compose.onNodeWithText("Enable in Settings").performScrollTo().performClick()
        compose.onNodeWithText("Accessibility access").assertIsDisplayed()
        compose.onNodeWithText("No thanks").performClick()
        compose.onNodeWithText("Accessibility access").assertDoesNotExist()
        assertNull(shadowOf(app).nextStartedActivity)

        compose.onNodeWithText("Enable in Settings").performScrollTo().performClick()
        compose.onNodeWithText("Agree").performClick()
        compose.waitForIdle()
        assertEquals(Settings.ACTION_ACCESSIBILITY_SETTINGS, shadowOf(app).nextStartedActivity.action)
    }

    @Test
    fun cardPermissionIsOfferedUntilItIsAllowed() {
        val button = "Allow the \"Blocked\" card"
        ShadowSettings.setCanDrawOverlays(false)
        compose.onNodeWithText(button).assertDoesNotExist() // first the service, then the card
        Settings.Secure.putString(
            app.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            "${app.packageName}/com.focusguard.blocker.BlockAccessibilityService"
        )
        compose.mainClock.advanceTimeBy(2_000)
        waitForText(button)
        compose.onNodeWithText(button).performScrollTo().performClick()
        compose.waitForIdle()
        val intent = shadowOf(app).nextStartedActivity
        assertEquals(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, intent.action)
        assertEquals("package:${app.packageName}", intent.dataString)

        ShadowSettings.setCanDrawOverlays(true)
        compose.mainClock.advanceTimeBy(2_000)
        compose.waitForIdle()
        compose.onNodeWithText(button).assertDoesNotExist()
    }

    @Test
    fun pausedFocusSessionIsNotShownAsEnforced() {
        val focused = BlockConfig(generalApps = listOf("a.b")).startFocus(LocalDateTime.now(), 25)
        runBlocking { repo.update { focused } }
        waitForText("is enforced until")
        runBlocking { repo.update { focused.copy(masterEnabled = false) } }
        waitForText("Paused – nothing is blocked")
        compose.onNodeWithText("is enforced until", substring = true).assertDoesNotExist()
    }
}
