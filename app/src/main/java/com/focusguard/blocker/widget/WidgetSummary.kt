package com.focusguard.blocker.widget

import com.focusguard.blocker.BlockConfig
import com.focusguard.blocker.formatClock
import com.focusguard.blocker.toLocalDateTime
import java.time.LocalDateTime

/** Visual state of the home-screen widget. */
enum class WidgetTone { ENGINE_OFF, PAUSED, FOCUS, ACTIVE, IDLE }

/** Quick actions the widget's two buttons can trigger. */
enum class WidgetAction(val label: String) {
    START_FOCUS("Focus ${FocusWidgetDefaults.FOCUS_MINUTES} min"),
    STOP_FOCUS("Stop focus"),
    EXTEND_FOCUS("+${FocusWidgetDefaults.EXTEND_MINUTES} min"),
    PAUSE("Pause all"),
    RESUME("Resume"),
}

object FocusWidgetDefaults {
    const val FOCUS_MINUTES = 25
    const val EXTEND_MINUTES = 15
}

/** Everything the widget displays, computed from the config without touching Android APIs. */
data class WidgetSummary(
    val tone: WidgetTone,
    val badge: String,
    val headline: String,
    val detail: String,
    val next: String?,
    /** End of the running focus session (epoch millis) for the countdown, or null. */
    val focusEndMillis: Long?,
    val primary: WidgetAction,
    val secondary: WidgetAction,
)

fun summarizeForWidget(config: BlockConfig, engineEnabled: Boolean, now: LocalDateTime): WidgetSummary {
    val focusActive = config.isFocusEnforced(now)
    val generalApps = config.resolvedGeneralApps().size
    val generalScope =
        if (config.generalAllowSelected) "all apps except $generalApps allowed"
        else "$generalApps app(s)"

    if (!engineEnabled) {
        return WidgetSummary(
            tone = WidgetTone.ENGINE_OFF,
            badge = "OFF",
            headline = "Engine off",
            detail = "Accessibility access is off – nothing is blocked. Tap to open FocusGuard.",
            next = if (focusActive) "Ends ${formatClock(config.focusUntilMillis.toLocalDateTime(), now)}" else null,
            focusEndMillis = if (focusActive) config.focusUntilMillis else null,
            primary = if (focusActive) WidgetAction.STOP_FOCUS else WidgetAction.START_FOCUS,
            secondary = when {
                focusActive -> WidgetAction.EXTEND_FOCUS
                config.masterEnabled -> WidgetAction.PAUSE
                else -> WidgetAction.RESUME
            },
        )
    }

    if (!config.masterEnabled) {
        return WidgetSummary(
            tone = WidgetTone.PAUSED,
            badge = "PAUSED",
            headline = "Paused",
            detail = "All rules are paused until you resume.",
            next = null,
            focusEndMillis = null,
            primary = WidgetAction.START_FOCUS,
            secondary = WidgetAction.RESUME,
        )
    }

    val schedules = config.activeSchedules(now)
    val nextChange = config.nextRuleChange(now)

    if (focusActive) {
        val extra = if (schedules.isEmpty()) "" else " + ${schedules.size} schedule(s)"
        val detail =
            if (!config.generalAllowSelected && generalApps == 0)
                "Your General list is empty – choose apps in FocusGuard.$extra"
            else "Blocking $generalScope$extra"
        return WidgetSummary(
            tone = WidgetTone.FOCUS,
            badge = "FOCUS",
            headline = "Focus",
            detail = detail,
            next = "Ends ${formatClock(config.focusUntilMillis.toLocalDateTime(), now)}",
            focusEndMillis = config.focusUntilMillis,
            primary = WidgetAction.STOP_FOCUS,
            secondary = WidgetAction.EXTEND_FOCUS,
        )
    }

    val activeNames = buildList {
        if (config.generalEnabled && config.generalCanBlock()) add("General block ($generalScope)")
        schedules.forEach { add(it.name.ifBlank { "Schedule" }) }
    }
    if (activeNames.isNotEmpty()) {
        return WidgetSummary(
            tone = WidgetTone.ACTIVE,
            badge = "ON",
            headline = "Blocking",
            detail = activeNames.joinToString(", "),
            next = nextChange?.let { "Changes ${formatClock(it, now)}" },
            focusEndMillis = null,
            primary = WidgetAction.START_FOCUS,
            secondary = WidgetAction.PAUSE,
        )
    }

    val upcoming = nextChange?.let { t ->
        val starting = config.activeSchedules(t).firstOrNull()?.name?.ifBlank { null } ?: "Schedule"
        "Next: $starting ${formatClock(t, now)}"
    }
    return WidgetSummary(
        tone = WidgetTone.IDLE,
        badge = "IDLE",
        headline = "Not blocking",
        detail = when {
            config.generalEnabled -> "General block is on, but its list is empty – choose apps in FocusGuard."
            config.schedules.none { it.enabled } -> "No rule active. Start a focus session to block your General list."
            else -> "No rule is active right now."
        },
        next = upcoming,
        focusEndMillis = null,
        primary = WidgetAction.START_FOCUS,
        secondary = WidgetAction.PAUSE,
    )
}
