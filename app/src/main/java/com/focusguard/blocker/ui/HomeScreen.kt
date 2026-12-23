package com.focusguard.blocker.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.focusguard.blocker.BlockAccessibilityService
import com.focusguard.blocker.BlockConfig
import com.focusguard.blocker.BlockRepo
import com.focusguard.blocker.formatClock
import com.focusguard.blocker.toEpochMillis
import com.focusguard.blocker.toLocalDateTime
import com.focusguard.blocker.widget.FocusWidgetProvider
import java.time.LocalDateTime
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val PRIVACY_POLICY_URL =
    "https://github.com/woldbx/FocusGuard-AppBlocker/blob/main/PRIVACY.md"

/**
 * Prominent disclosure for the Accessibility service. Google Play requires it, and the user
 * must agree to it before the app opens the Accessibility settings.
 */
@Composable
fun AccessibilityDisclosureDialog(onAgree: () -> Unit, onDecline: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDecline,
        title = { Text("Accessibility access") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("FocusGuard uses Android's AccessibilityService API to block the apps that you choose.")
                Text("What it accesses: the name of the app that opens on your screen.")
                Text("Why: if your rules block that app, FocusGuard sends you back to the home screen.")
                Text("FocusGuard does not read the content of your screen or what you type. It does not store or share the apps that you open, and no data leaves your device.")
                Text("If you agree, turn on \"FocusGuard App Blocker\" on the next screen. You can turn it off there at any time.")
            }
        },
        confirmButton = { Button(onClick = onAgree) { Text("Agree") } },
        dismissButton = { TextButton(onClick = onDecline) { Text("No thanks") } },
    )
}

@Composable
fun HomeScreen(
    config: BlockConfig,
    repo: BlockRepo,
    scope: CoroutineScope,
    onOpenApps: () -> Unit,
    onOpenSchedules: () -> Unit,
) {
    val context = LocalContext.current
    var serviceRunning by remember {
        mutableStateOf(BlockAccessibilityService.isAccessibilityEnabled(context))
    }
    var canShowCard by remember { mutableStateOf(Settings.canDrawOverlays(context)) }
    LaunchedEffect(Unit) {
        while (true) {
            canShowCard = Settings.canDrawOverlays(context)
            val running = BlockAccessibilityService.isAccessibilityEnabled(context)
            if (running != serviceRunning) FocusWidgetProvider.refreshAll(context)
            serviceRunning = running
            delay(1500)
        }
    }
    val settingsUnreadable by repo.settingsUnreadableFlow.collectAsState(initial = false)
    var showDisclosure by rememberSaveable { mutableStateOf(false) }
    if (showDisclosure) {
        AccessibilityDisclosureDialog(
            onAgree = {
                showDisclosure = false
                context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            },
            onDecline = { showDisclosure = false },
        )
    }
    // Ticks once per second so the focus countdown stays live.
    var now by remember { mutableStateOf(LocalDateTime.now()) }
    LaunchedEffect(config.focusUntilMillis) {
        while (true) {
            now = LocalDateTime.now()
            delay(1000)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (settingsUnreadable) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Saved settings could not be read",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.error
                    )
                    Text(
                        "FocusGuard now uses the default settings, so your rules are not enforced. Set up your rules again. A copy of the old data stays on this device.",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        }

        // Master switch
        Card(Modifier.fillMaxWidth()) {
            Row(
                Modifier.fillMaxWidth().padding(16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Blocking enabled", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Master switch – pause or resume every rule at once.",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                Switch(
                    checked = config.masterEnabled,
                    onCheckedChange = { v -> scope.launch { repo.update { it.copy(masterEnabled = v) } } }
                )
            }
        }

        // Focus session
        val focusActive = config.isFocusActive(now)
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Focus session", style = MaterialTheme.typography.titleMedium)
                if (focusActive) {
                    val remaining = ((config.focusUntilMillis - now.toEpochMillis()) / 1000).coerceAtLeast(0)
                    Text(
                        String.format(Locale.US, "%d:%02d left", remaining / 60, remaining % 60),
                        style = MaterialTheme.typography.headlineSmall
                    )
                    Text(
                        if (config.isFocusEnforced(now))
                            "Your General block list is enforced until " +
                                formatClock(config.focusUntilMillis.toLocalDateTime(), now) + ", even if General block is off."
                        else
                            "Paused – nothing is blocked while \"Blocking enabled\" is off. The session time continues.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { scope.launch { repo.update { it.stopFocus() } } }) { Text("Stop") }
                        OutlinedButton(onClick = {
                            scope.launch { repo.update { it.extendFocus(LocalDateTime.now(), 15) } }
                        }) { Text("+15 min") }
                    }
                } else {
                    Text(
                        "Temporarily enforce your General block list (Apps tab) for a fixed time. Also available from the home-screen widget.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(25, 50, 90).forEach { minutes ->
                            OutlinedButton(onClick = {
                                scope.launch { repo.update { it.startFocus(LocalDateTime.now(), minutes) } }
                            }) { Text("$minutes min") }
                        }
                    }
                }
            }
        }

        // General block
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("General block", style = MaterialTheme.typography.titleMedium)
                        Text(
                            if (config.generalAllowSelected)
                                "Allowed apps are exempt; other user apps are blocked all day, every day."
                            else
                                "Selected apps are blocked at ALL times – all day, every day.",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    Switch(
                        checked = config.generalEnabled,
                        onCheckedChange = { v -> scope.launch { repo.update { it.copy(generalEnabled = v) } } }
                    )
                }
                Text(
                    "${config.resolvedGeneralApps().size} app(s) ${if (config.generalAllowSelected) "allowed" else "selected to block"}" +
                        (config.savedAppLists.firstOrNull { it.id == config.generalSavedListId }?.let { " • List: ${it.name}" } ?: ""),
                    style = MaterialTheme.typography.bodyMedium
                )
                OutlinedButton(onOpenApps) { Text("Choose apps") }
                Text(
                    "For time-limited windows instead, create rules on the Schedules tab.",
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }

        // Blocking engine status
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    if (serviceRunning) "Blocking engine: active" else "Blocking engine: NOT enabled",
                    style = MaterialTheme.typography.titleMedium
                )
                Text(
                    "FocusGuard needs Accessibility access to notice when a blocked app opens and send you back to the home screen. It works fully on your device and does not collect or send any data.",
                    style = MaterialTheme.typography.bodySmall
                )
                if (!serviceRunning) {
                    Button(onClick = { showDisclosure = true }) { Text("Enable in Settings") }
                } else if (!canShowCard) {
                    Text(
                        "Optional: let FocusGuard show a short \"Blocked\" card, so that you know why an app closed. Allow \"Display over other apps\" for FocusGuard on the next screen.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    OutlinedButton(onClick = {
                        // Some devices do not have this settings screen; that must not crash the app.
                        runCatching {
                            context.startActivity(
                                Intent(
                                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                    Uri.parse("package:${context.packageName}")
                                )
                            )
                        }
                    }) { Text("Allow the \"Blocked\" card") }
                }
                TextButton(onClick = {
                    // A phone without a browser cannot open the link; that must not crash the app.
                    runCatching {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(PRIVACY_POLICY_URL)))
                    }
                }) { Text("Privacy policy") }
            }
        }

        // Schedule summary
        val activeSchedules = config.schedules.count { it.enabled }
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Schedules", style = MaterialTheme.typography.titleMedium)
                val runningNow = config.activeSchedules(now).size
                Text(
                    when {
                        config.schedules.isEmpty() ->
                            "No schedules yet. Create one to block apps during certain hours or on certain days."
                        !config.masterEnabled -> "Blocking is paused, so no schedule is enforced."
                        activeSchedules == 0 -> "All ${config.schedules.size} schedule(s) are paused."
                        else -> "$activeSchedules enabled schedule(s), $runningNow blocking right now."
                    },
                    style = MaterialTheme.typography.bodyMedium
                )
                OutlinedButton(onOpenSchedules) { Text("Manage schedules") }
            }
        }

        Spacer(Modifier.height(8.dp))
        Text(
            "How blocking works",
            style = MaterialTheme.typography.titleMedium
        )
        Text(
            "When you open a blocked app, FocusGuard immediately returns you to the home screen. If you allow it, a short 'Blocked' card tells you why.",
            style = MaterialTheme.typography.bodySmall
        )
    }
}
