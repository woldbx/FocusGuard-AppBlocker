package com.focusguard.blocker

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.time.LocalDateTime
import java.time.ZoneId

val Context.blockDataStore by preferencesDataStore(name = "focusguard_config")

/**
 * One time-based blocking rule.
 *
 * @param days java.time.DayOfWeek values (1 = Monday ... 7 = Sunday).
 *             An empty set means "applies on every day of the week".
 * @param startMinutes / endMinutes minutes from midnight; windows may cross midnight.
 * @param allDay if true, the schedule blocks for the entire selected days.
 */
@Serializable
data class Schedule(
    val id: Long,
    val name: String = "",
    val apps: List<String> = emptyList(),
    val days: Set<Int> = emptySet(),
    val startMinutes: Int = 22 * 60,
    val endMinutes: Int = 23 * 60,
    val allDay: Boolean = false,
    /** False = block selected apps; true = allow selected apps and block other eligible apps while active. */
    val allowSelected: Boolean = false,
    val enabled: Boolean = true,
    /** ID of a shared app list; [apps] remains a snapshot for old data and unlinking. */
    val savedListId: String? = null,
)

@Serializable
data class SavedAppList(
    val id: String,
    val name: String,
    val apps: List<String> = emptyList(),
)

/** Everything the blocker needs, persisted as JSON in DataStore. */
@Serializable
data class BlockConfig(
    val masterEnabled: Boolean = true,
    val generalEnabled: Boolean = false,
    val generalApps: List<String> = emptyList(),
    /** False = block selected apps; true = allow selected apps and block other eligible apps. */
    val generalAllowSelected: Boolean = false,
    val schedules: List<Schedule> = emptyList(),
    val savedAppLists: List<SavedAppList> = emptyList(),
    /** ID of the shared list used for General Block; [generalApps] is a fallback snapshot. */
    val generalSavedListId: String? = null,
    /**
     * End of the current focus session (epoch millis), 0 = none. While a focus session runs,
     * the General block rule is enforced even if [generalEnabled] is off.
     */
    val focusUntilMillis: Long = 0L,
) {
    /** Decide whether [packageName] may open right now. */
    fun isAppBlocked(
        packageName: String,
        now: LocalDateTime,
        isEligibleUserApp: Boolean = true,
    ): Boolean {
        if (!masterEnabled || !isEligibleUserApp) return false
        if (isGeneralActive(now)) {
            val apps = resolvedGeneralApps()
            if (generalAllowSelected && packageName !in apps) return true
            if (!generalAllowSelected && packageName in apps) return true
        }
        return activeSchedules(now).any { schedule ->
            val apps = resolvedApps(schedule)
            if (schedule.allowSelected) packageName !in apps else packageName in apps
        }
    }

    fun isFocusActive(now: LocalDateTime): Boolean = focusUntilMillis > now.toEpochMillis()

    /** General block applies when switched on, or temporarily during a focus session. */
    fun isGeneralActive(now: LocalDateTime): Boolean = generalEnabled || isFocusActive(now)

    /** Whether a focus session is really blocking now: a paused master switch overrides it. */
    fun isFocusEnforced(now: LocalDateTime): Boolean = masterEnabled && isFocusActive(now)

    /** An empty block-list blocks nothing; an empty allow-list blocks every eligible app. */
    fun generalCanBlock(): Boolean = generalAllowSelected || resolvedGeneralApps().isNotEmpty()

    /** Enabled schedules that are in their window at [now] and can block something. */
    fun activeSchedules(now: LocalDateTime): List<Schedule> = schedules.filter { schedule ->
        schedule.enabled &&
            (schedule.allowSelected || resolvedApps(schedule).isNotEmpty()) &&
            schedule.contains(now)
    }

    /** Number of rules (General block / focus session + schedules) enforcing at [now]; 0 if paused. */
    fun activeRuleCount(now: LocalDateTime): Int =
        if (!masterEnabled) 0 else (if (isGeneralActive(now) && generalCanBlock()) 1 else 0) + activeSchedules(now).size

    /** Start (or replace) a focus session of [minutes]; also resumes the master switch. */
    fun startFocus(now: LocalDateTime, minutes: Int): BlockConfig {
        require(minutes > 0) { "Focus length must be positive" }
        return copy(masterEnabled = true, focusUntilMillis = now.toEpochMillis() + minutes * 60_000L)
    }

    /** Add [minutes] to a running focus session, or start one. */
    fun extendFocus(now: LocalDateTime, minutes: Int): BlockConfig =
        if (!isFocusActive(now)) startFocus(now, minutes)
        else copy(masterEnabled = true, focusUntilMillis = focusUntilMillis + minutes * 60_000L)

    fun stopFocus(): BlockConfig = copy(focusUntilMillis = 0L)

    /**
     * The next moment after [now] at which the set of active rules changes (a schedule starts
     * or ends, or the focus session ends), looking up to a week ahead; null if nothing changes.
     */
    fun nextRuleChange(now: LocalDateTime): LocalDateTime? {
        val today = now.toLocalDate()
        val candidates = sortedSetOf<LocalDateTime>()
        if (isFocusActive(now)) candidates += focusUntilMillis.toLocalDateTime()
        for (offset in 0L..8L) {
            val date = today.plusDays(offset)
            candidates += date.atStartOfDay()
            schedules.filter { it.enabled && !it.allDay }.forEach { s ->
                candidates += date.atStartOfDay().plusMinutes(s.startMinutes.toLong())
                candidates += date.atStartOfDay().plusMinutes(s.endMinutes.toLong())
            }
        }
        fun state(t: LocalDateTime) = isGeneralActive(t) to activeSchedules(t).map { it.id }.toSet()
        val current = state(now)
        return candidates.firstOrNull { it.isAfter(now) && state(it) != current }
    }

    fun resolvedGeneralApps(): List<String> =
        savedAppLists.firstOrNull { it.id == generalSavedListId }?.apps ?: generalApps

    fun resolvedApps(schedule: Schedule): List<String> =
        savedAppLists.firstOrNull { it.id == schedule.savedListId }?.apps ?: schedule.apps

    fun linkGeneralAppList(listId: String?): BlockConfig {
        val list = savedAppLists.firstOrNull { it.id == listId }
        return if (listId == null) copy(generalApps = resolvedGeneralApps(), generalSavedListId = null)
        else list?.let { copy(generalApps = it.apps, generalSavedListId = it.id) } ?: this
    }

    fun updateGeneralApps(apps: List<String>): BlockConfig {
        val selected = apps.distinct()
        val linkedList = savedAppLists.firstOrNull { it.id == generalSavedListId }
        return if (linkedList == null) copy(generalApps = selected, generalSavedListId = null)
        else upsertSavedAppList(linkedList.copy(apps = selected))
    }

    fun linkScheduleAppList(scheduleId: Long, listId: String?): BlockConfig {
        val list = savedAppLists.firstOrNull { it.id == listId }
        return copy(schedules = schedules.map { schedule ->
            if (schedule.id != scheduleId) schedule
            else if (listId == null) schedule.copy(apps = resolvedApps(schedule), savedListId = null)
            else list?.let { schedule.copy(apps = it.apps, savedListId = it.id) } ?: schedule
        })
    }

    fun updateScheduleApps(scheduleId: Long, apps: List<String>): BlockConfig {
        val selected = apps.distinct()
        val schedule = schedules.firstOrNull { it.id == scheduleId } ?: return this
        val linkedList = savedAppLists.firstOrNull { it.id == schedule.savedListId }
        if (linkedList != null) return upsertSavedAppList(linkedList.copy(apps = selected))
        return copy(schedules = schedules.map {
            if (it.id == scheduleId) it.copy(apps = selected, savedListId = null) else it
        })
    }

    fun upsertSavedAppList(list: SavedAppList): BlockConfig {
        val normalized = list.copy(name = list.name.trim(), apps = list.apps.distinct())
        require(normalized.name.isNotEmpty()) { "Saved list name must not be blank" }
        require(savedAppLists.none { it.id != normalized.id && it.name.equals(normalized.name, ignoreCase = true) }) {
            "A saved list with this name already exists"
        }
        val updatedSchedules = schedules.map { schedule ->
            if (schedule.savedListId == normalized.id) schedule.copy(apps = normalized.apps) else schedule
        }
        return copy(
            savedAppLists = savedAppLists.filterNot { it.id == normalized.id } + normalized,
            generalApps = if (generalSavedListId == normalized.id) normalized.apps else generalApps,
            schedules = updatedSchedules,
        )
    }

    fun deleteSavedAppList(listId: String): BlockConfig {
        val list = savedAppLists.firstOrNull { it.id == listId } ?: return this
        return copy(
            savedAppLists = savedAppLists.filterNot { it.id == listId },
            generalApps = if (generalSavedListId == listId) list.apps else generalApps,
            generalSavedListId = if (generalSavedListId == listId) null else generalSavedListId,
            schedules = schedules.map { schedule ->
                if (schedule.savedListId == listId) schedule.copy(apps = list.apps, savedListId = null) else schedule
            },
        )
    }
}

/**
 * Whether this schedule is active at [now]. For overnight windows, the selected day
 * belongs to the window's start; the after-midnight portion therefore uses yesterday's day.
 * Time windows are half-open ([start, end)); equal start/end times match nothing unless allDay.
 */
fun Schedule.contains(now: LocalDateTime): Boolean {
    val currentDay = now.dayOfWeek.value
    val minutes = now.hour * 60 + now.minute
    if (allDay) return days.isEmpty() || currentDay in days

    return when {
        startMinutes < endMinutes ->
            (days.isEmpty() || currentDay in days) && minutes >= startMinutes && minutes < endMinutes
        startMinutes > endMinutes -> when {
            minutes >= startMinutes -> days.isEmpty() || currentDay in days
            minutes < endMinutes -> {
                val startDay = if (currentDay == 1) 7 else currentDay - 1
                days.isEmpty() || startDay in days
            }
            else -> false
        }
        else -> false
    }
}

/**
 * System-integrated apps are excluded, even when their installed package was updated.
 * Home-screen launchers and keyboards are excluded too: blocking the launcher (e.g. a third-party
 * launcher in allow-list mode) would make "go Home" itself blocked and lock the phone in a loop.
 */
fun isEligibleUserApp(isSystemApp: Boolean, isLauncherOrKeyboard: Boolean = false): Boolean =
    !isSystemApp && !isLauncherOrKeyboard

fun LocalDateTime.toEpochMillis(): Long = atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

fun Long.toLocalDateTime(): LocalDateTime =
    java.time.Instant.ofEpochMilli(this).atZone(ZoneId.systemDefault()).toLocalDateTime()

/** "21:30" today, "tomorrow 06:00", or "Tue 22:00" for later days (relative to [now]). */
fun formatClock(time: LocalDateTime, now: LocalDateTime): String {
    val clock = String.format(java.util.Locale.US, "%02d:%02d", time.hour, time.minute)
    val days = java.time.temporal.ChronoUnit.DAYS.between(now.toLocalDate(), time.toLocalDate())
    return when (days) {
        0L -> clock
        1L -> "tomorrow $clock"
        else -> time.dayOfWeek.getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.US) + " " + clock
    }
}

/** Shared store helpers used by both the UI and the accessibility service. */
object BlockStore {
    val KEY = stringPreferencesKey("focusguard_config")
    /** Copy of settings that could not be read, kept so that a later change cannot destroy them. */
    val UNREADABLE_BACKUP_KEY = stringPreferencesKey("focusguard_config_unreadable_backup")
    val json = Json { ignoreUnknownKeys = true }

    fun decode(raw: String?): BlockConfig = decodeOrNull(raw) ?: BlockConfig()

    /** True if settings exist but cannot be read; [decode] then returns the defaults. */
    fun isUnreadable(raw: String?): Boolean = raw != null && decodeOrNull(raw) == null

    private fun decodeOrNull(raw: String?): BlockConfig? =
        raw?.let { runCatching { json.decodeFromString(BlockConfig.serializer(), it) }.getOrNull() }

    suspend fun current(store: DataStore<Preferences>): BlockConfig =
        decode(store.data.first()[KEY])
}

/** Small repository wrapper around DataStore. */
class BlockRepo(private val context: Context) {
    val configFlow: Flow<BlockConfig> = context.blockDataStore.data.map { prefs ->
        BlockStore.decode(prefs[BlockStore.KEY])
    }

    /** True while the saved settings cannot be read and the defaults are used instead. */
    val settingsUnreadableFlow: Flow<Boolean> = context.blockDataStore.data.map { prefs ->
        BlockStore.isUnreadable(prefs[BlockStore.KEY])
    }

    suspend fun current(): BlockConfig = BlockStore.current(context.blockDataStore)

    suspend fun update(transform: (BlockConfig) -> BlockConfig) {
        context.blockDataStore.edit { prefs ->
            val raw = prefs[BlockStore.KEY]
            if (raw != null && BlockStore.isUnreadable(raw)) prefs[BlockStore.UNREADABLE_BACKUP_KEY] = raw
            val current = BlockStore.decode(raw)
            prefs[BlockStore.KEY] = BlockStore.json.encodeToString(BlockConfig.serializer(), transform(current))
        }
        // Keep home-screen widgets in sync with every change made in the app or from a widget.
        com.focusguard.blocker.widget.FocusWidgetProvider.refreshAll(context)
    }
}
