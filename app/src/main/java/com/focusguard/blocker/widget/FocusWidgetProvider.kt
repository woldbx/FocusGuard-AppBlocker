package com.focusguard.blocker.widget

import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.view.View
import android.widget.RemoteViews
import com.focusguard.blocker.BlockAccessibilityService
import com.focusguard.blocker.BlockRepo
import com.focusguard.blocker.BlockStore
import com.focusguard.blocker.MainActivity
import com.focusguard.blocker.R
import com.focusguard.blocker.blockDataStore
import com.focusguard.blocker.toEpochMillis
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDateTime

/**
 * Home-screen widget: shows whether blocking is on, the running focus session with a live
 * countdown, which rules are active and when that changes next, and offers quick actions
 * (start/stop/extend a focus session, pause/resume everything).
 */
class FocusWidgetProvider : AppWidgetProvider() {

    companion object {
        private const val ACTION_PREFIX = "com.focusguard.blocker.widget."
        const val ACTION_REFRESH = ACTION_PREFIX + "REFRESH"
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        /** Renders run one at a time so a stale render can never overwrite a newer one. */
        @OptIn(ExperimentalCoroutinesApi::class)
        private val renderDispatcher = Dispatchers.Default.limitedParallelism(1)

        /** Redraw every placed widget (cheap no-op when none is placed). */
        fun refreshAll(context: Context) {
            val app = context.applicationContext
            scope.launch { renderAll(app) }
        }

        internal suspend fun renderAll(context: Context) = withContext(renderDispatcher) {
            renderAllNow(context)
        }

        private suspend fun renderAllNow(context: Context) {
            val manager = AppWidgetManager.getInstance(context) ?: return
            val ids = manager.getAppWidgetIds(ComponentName(context, FocusWidgetProvider::class.java))
            if (ids.isEmpty()) {
                cancelRefresh(context)
                return
            }
            val config = BlockStore.current(context.blockDataStore)
            val now = LocalDateTime.now()
            val summary = summarizeForWidget(
                config,
                engineEnabled = BlockAccessibilityService.isAccessibilityEnabled(context),
                now = now,
            )
            val views = buildViews(context, summary, now)
            ids.forEach { manager.updateAppWidget(it, views) }

            // Redraw when the focus session ends or a schedule starts/stops.
            val next = listOfNotNull(
                summary.focusEndMillis,
                config.nextRuleChange(now)?.toEpochMillis(),
            ).minOrNull()
            if (next != null) scheduleRefresh(context, next) else cancelRefresh(context)
        }

        private fun buildViews(context: Context, s: WidgetSummary, now: LocalDateTime): RemoteViews =
            RemoteViews(context.packageName, R.layout.widget_focus).apply {
                val accent = context.getColor(
                    when (s.tone) {
                        WidgetTone.ENGINE_OFF -> R.color.widget_engine_off
                        WidgetTone.PAUSED -> R.color.widget_paused
                        WidgetTone.FOCUS -> R.color.widget_focus
                        WidgetTone.ACTIVE -> R.color.widget_active
                        WidgetTone.IDLE -> R.color.widget_idle
                    }
                )
                setInt(R.id.widget_icon, "setColorFilter", accent)
                setTextViewText(R.id.widget_badge, s.badge)
                setTextColor(R.id.widget_badge, accent)
                setTextViewText(R.id.widget_headline, s.headline)
                setTextViewText(R.id.widget_detail, s.detail)
                setTextViewText(R.id.widget_next, s.next.orEmpty())
                setViewVisibility(R.id.widget_next, if (s.next == null) View.GONE else View.VISIBLE)

                if (s.focusEndMillis != null) {
                    val remaining = (s.focusEndMillis - now.toEpochMillis()).coerceAtLeast(0L)
                    setChronometer(R.id.widget_timer, SystemClock.elapsedRealtime() + remaining, null, true)
                    setChronometerCountDown(R.id.widget_timer, true)
                    setTextColor(R.id.widget_timer, accent)
                    setViewVisibility(R.id.widget_timer, View.VISIBLE)
                } else {
                    setChronometer(R.id.widget_timer, SystemClock.elapsedRealtime(), null, false)
                    setViewVisibility(R.id.widget_timer, View.GONE)
                }

                setTextViewText(R.id.widget_primary, s.primary.label)
                setOnClickPendingIntent(R.id.widget_primary, actionIntent(context, s.primary))
                setTextViewText(R.id.widget_secondary, s.secondary.label)
                setOnClickPendingIntent(R.id.widget_secondary, actionIntent(context, s.secondary))

                val open = Intent(context, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                setOnClickPendingIntent(
                    R.id.widget_root,
                    PendingIntent.getActivity(context, 0, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                )
            }

        private fun actionIntent(context: Context, action: WidgetAction): PendingIntent {
            val intent = Intent(context, FocusWidgetProvider::class.java).setAction(ACTION_PREFIX + action.name)
            return PendingIntent.getBroadcast(
                context, action.ordinal + 1, intent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
        }

        private fun refreshIntent(context: Context): PendingIntent = PendingIntent.getBroadcast(
            context, 0,
            Intent(context, FocusWidgetProvider::class.java).setAction(ACTION_REFRESH),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        private fun scheduleRefresh(context: Context, atMillis: Long) {
            val alarms = context.getSystemService(AlarmManager::class.java) ?: return
            // Inexact is fine: blocking itself checks the clock on every app switch; this only redraws.
            alarms.setAndAllowWhileIdle(AlarmManager.RTC, atMillis + 1_000L, refreshIntent(context))
        }

        private fun cancelRefresh(context: Context) {
            context.getSystemService(AlarmManager::class.java)?.cancel(refreshIntent(context))
        }
    }

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        launchAsync { renderAll(context.applicationContext) }
    }

    override fun onDisabled(context: Context) {
        cancelRefresh(context)
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        val app = context.applicationContext
        val actionName = intent.action ?: return
        if (actionName == ACTION_REFRESH) {
            launchAsync { renderAll(app) }
            return
        }
        if (!actionName.startsWith(ACTION_PREFIX)) return
        val action = runCatching { WidgetAction.valueOf(actionName.removePrefix(ACTION_PREFIX)) }.getOrNull() ?: return
        launchAsync {
            val now = LocalDateTime.now()
            BlockRepo(app).update { config ->
                when (action) {
                    WidgetAction.START_FOCUS -> config.startFocus(now, FocusWidgetDefaults.FOCUS_MINUTES)
                    WidgetAction.STOP_FOCUS -> config.stopFocus()
                    WidgetAction.EXTEND_FOCUS -> config.extendFocus(now, FocusWidgetDefaults.EXTEND_MINUTES)
                    WidgetAction.PAUSE -> config.copy(masterEnabled = false)
                    WidgetAction.RESUME -> config.copy(masterEnabled = true)
                }
            }
            renderAll(app)
        }
    }

    private fun BroadcastReceiver.launchAsync(block: suspend () -> Unit) {
        val pending = goAsync()
        scope.launch {
            try {
                block()
            } finally {
                pending.finish()
            }
        }
    }
}
