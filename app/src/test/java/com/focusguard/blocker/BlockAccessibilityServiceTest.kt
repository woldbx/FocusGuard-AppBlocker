package com.focusguard.blocker

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.os.Looper
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import androidx.datastore.preferences.core.edit
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowSettings
import org.robolectric.shadows.ShadowWindowManagerImpl
import java.time.LocalDateTime

/** Runs the real blocking service, especially rules that start while an app is already open. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BlockAccessibilityServiceTest {
    private val app = "com.example.social"
    private val other = "com.example.other"
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val repo = BlockRepo(context)
    private lateinit var controller: ServiceController<BlockAccessibilityService>
    private val service get() = controller.get()

    @Before
    fun setUp() {
        runBlocking { repo.update { BlockConfig() } }
        listOf(app, other).forEach { name ->
            shadowOf(context.packageManager).installPackage(PackageInfo().apply {
                packageName = name
                applicationInfo = ApplicationInfo().apply { packageName = name }
            })
        }
        controller = Robolectric.buildService(BlockAccessibilityService::class.java).create()
        // Android calls this protected method when it binds the service.
        BlockAccessibilityService::class.java.getDeclaredMethod("onServiceConnected")
            .apply { isAccessible = true }.invoke(service)
        settle()
    }

    @After
    fun tearDown() {
        controller.destroy()
    }

    /** Let the service's config collector run, then its main-thread work. */
    private fun settle() = repeat(10) {
        Thread.sleep(30)
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun setConfig(config: BlockConfig) {
        runBlocking { repo.update { config } }
        settle()
    }

    private fun open(pkg: String) {
        val event = AccessibilityEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED)
        event.packageName = pkg
        service.onAccessibilityEvent(event)
    }

    private fun tick() {
        context.sendBroadcast(Intent(Intent.ACTION_TIME_TICK))
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun homeCount() =
        shadowOf(service).globalActionsPerformed.count { it == AccessibilityService.GLOBAL_ACTION_HOME }

    @Test
    fun openingABlockedAppGoesHome() {
        setConfig(BlockConfig(generalEnabled = true, generalApps = listOf(app)))
        open(other)
        assertEquals(0, homeCount())
        open(app)
        assertEquals(1, homeCount())
    }

    private fun cards() = Shadow.extract<ShadowWindowManagerImpl>(
        service.getSystemService(WindowManager::class.java)
    ).views

    @Test
    fun blockedCardIsShownOnlyWithPermission() {
        setConfig(BlockConfig(generalEnabled = true, generalApps = listOf(app)))
        ShadowSettings.setCanDrawOverlays(false)
        open(app)
        assertEquals(0, cards().size)

        ShadowSettings.setCanDrawOverlays(true)
        open(app)
        assertEquals(1, cards().size)
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(3))
        assertEquals("the card closes by itself", 0, cards().size)
        assertEquals(2, homeCount())
    }

    @Test
    fun scheduleStartClosesTheAppThatIsAlreadyOpen() {
        val start = LocalDateTime.of(2026, 10, 14, 22, 0)
        service.clock = { start.minusMinutes(1) }
        setConfig(BlockConfig(schedules = listOf(
            Schedule(id = 1, apps = listOf(app), startMinutes = 22 * 60, endMinutes = 23 * 60)
        )))
        open(app)
        tick()
        assertEquals(0, homeCount())
        service.clock = { start }
        tick()
        assertEquals(1, homeCount())
    }

    @Test
    fun focusStartClosesTheAppThatIsAlreadyOpen() {
        val config = BlockConfig(generalApps = listOf(app))
        setConfig(config)
        open(app)
        assertEquals(0, homeCount())
        setConfig(config.startFocus(LocalDateTime.now(), 25))
        assertTrue(homeCount() >= 1)
    }

    @Test
    fun anAppThatIsNoLongerOpenIsNotClosedAgain() {
        val config = BlockConfig(generalApps = listOf(app))
        setConfig(config)
        open(app)
        open(context.packageName) // the user switches to FocusGuard and starts a session there
        setConfig(config.startFocus(LocalDateTime.now(), 25))
        tick()
        assertEquals(0, homeCount())
    }

    @Test
    fun systemUiDoesNotHideTheOpenApp() {
        val config = BlockConfig(generalApps = listOf(app))
        setConfig(config)
        open(app)
        open("com.android.systemui")
        setConfig(config.copy(generalEnabled = true))
        assertTrue(homeCount() >= 1)
    }

    @Test
    fun unreadableSettingsAreReportedAndKeptWhenOverwritten() = runBlocking {
        val broken = "{not json"
        context.blockDataStore.edit { it[BlockStore.KEY] = broken }
        assertTrue(repo.settingsUnreadableFlow.first())

        repo.update { it.copy(generalEnabled = true) }
        repo.update { it.copy(generalEnabled = false) } // a second change must not replace the copy
        assertFalse(repo.settingsUnreadableFlow.first())
        assertEquals(broken, context.blockDataStore.data.first()[BlockStore.UNREADABLE_BACKUP_KEY])
    }
}
