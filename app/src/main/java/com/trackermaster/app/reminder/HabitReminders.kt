package com.trackermaster.app.reminder

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.trackermaster.app.MainActivity
import com.trackermaster.app.R
import com.trackermaster.app.TrackermasterApp
import com.trackermaster.core.data.progress.ProgressClock
import com.trackermaster.core.data.repository.HabitRepository
import com.trackermaster.core.domain.habits.HabitReminderRules
import com.trackermaster.core.domain.model.Habit
import com.trackermaster.core.domain.model.ProgressType
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Instant
import java.time.LocalDate
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Keeps one alarm for the nearest habit reminder. Each delivery, habit change or restart computes the next one
 * from the database, so edited, archived and deleted habits need no separate cancellation.
 */
@Singleton
class HabitReminders @Inject constructor(
    @ApplicationContext private val context: Context,
    private val habits: HabitRepository,
    private val clock: ProgressClock,
) {
    private val mutex = Mutex()
    private val prefs by lazy { context.getSharedPreferences("habit_reminders", Context.MODE_PRIVATE) }
    private val alarms by lazy { context.getSystemService(AlarmManager::class.java) }

    /** Reschedules whenever habits, events or schedules change while the process is alive. */
    suspend fun observe() {
        combine(habits.observeActiveHabits(), habits.observeEvents(), habits.observeScheduleHistory()) { _, _, _ -> }
            .collect {
                try { sync() } catch (e: CancellationException) { throw e } catch (e: Exception) { Log.w(TAG, "Reschedule failed", e) }
            }
    }

    suspend fun sync(clockChanged: Boolean = false) = mutex.withLock {
        // After a clock or zone change the stored instants no longer describe what was delivered.
        if (clockChanged) prefs.edit().remove(KEY_PENDING).remove(KEY_HANDLED).commit()
        val now = clock.wallMs()
        val pending = prefs.getLong(KEY_PENDING, 0)
        val handled = prefs.getLong(KEY_HANDLED, 0)
        // An inexact alarm may still be on its way: keep it instead of jumping to the next one.
        val delayed = pending > handled && pending in (now - GRACE_MS)..now
        arm(if (delayed) pending - 1 else maxOf(now, handled))
        restoreSnoozes(now)
    }

    suspend fun fire(at: Long) = mutex.withLock {
        val now = clock.wallMs()
        val onTime = now - at <= GRACE_MS
        if (at > prefs.getLong(KEY_HANDLED, 0)) {
            prefs.edit().putLong(KEY_HANDLED, at).commit()
            if (onTime) deliver(at)
        }
        arm(maxOf(if (onTime) at else now, prefs.getLong(KEY_HANDLED, 0)))
    }

    suspend fun complete(habitId: Long, day: LocalDate) {
        val habit = habits.getHabit(habitId)
        if (habit != null && !habit.archived && habit.progressType == ProgressType.CHECKBOX) {
            habits.completeDayWithUndo(habit, day)
            runCatching { com.trackermaster.core.widgets.WidgetRefresh.refreshHabits(context) }
        }
        dismiss(habitId)
    }

    suspend fun snooze(habitId: Long, day: LocalDate) = mutex.withLock {
        val at = clock.wallMs() + SNOOZE_MS
        prefs.edit().putString(SNOOZE_PREFIX + habitId, "$at|${day.toEpochDay()}").commit()
        setAlarm(at, snoozeAlarm(habitId))
        dismiss(habitId)
    }

    suspend fun fireSnooze(habitId: Long) = mutex.withLock {
        val day = prefs.getString(SNOOZE_PREFIX + habitId, null)?.substringAfter('|')?.toLongOrNull() ?: return@withLock
        prefs.edit().remove(SNOOZE_PREFIX + habitId).commit()
        val habit = habits.getHabit(habitId)?.takeUnless { it.archived } ?: return@withLock
        val date = LocalDate.ofEpochDay(day)
        if (HabitReminderRules.needsReminder(logOn(habitId, date))) notify(habit, date)
    }

    private suspend fun deliver(at: Long) {
        val instant = Instant.ofEpochMilli(at)
        val date = instant.atZone(clock.zone()).toLocalDate()
        val history = habits.observeScheduleHistory().first()
        val events = habits.observeEvents().first()
        val logs = habits.observeTodayHabits(date).first().associate { it.first.id to it.second }
        habits.observeActiveHabits().first().forEach { habit ->
            val due = HabitReminderRules.nextAfter(habit, instant.minusMillis(1), clock.zone(), history, events) == instant
            if (due && HabitReminderRules.needsReminder(logs[habit.id])) notify(habit, date)
        }
    }

    private suspend fun logOn(habitId: Long, date: LocalDate) =
        habits.observeTodayHabits(date).first().firstOrNull { it.first.id == habitId }?.second

    private suspend fun arm(after: Long) {
        val history = habits.observeScheduleHistory().first()
        val events = habits.observeEvents().first()
        val from = Instant.ofEpochMilli(after)
        val next = habits.observeActiveHabits().first()
            .mapNotNull { HabitReminderRules.nextAfter(it, from, clock.zone(), history, events) }.minOrNull()?.toEpochMilli()
        if (next == null) {
            alarms.cancel(reminderAlarm(0))
            prefs.edit().remove(KEY_PENDING).commit()
        } else {
            prefs.edit().putLong(KEY_PENDING, next).commit()
            setAlarm(next, reminderAlarm(next))
        }
    }

    private fun restoreSnoozes(now: Long) {
        prefs.all.keys.filter { it.startsWith(SNOOZE_PREFIX) }.forEach { key ->
            val id = key.removePrefix(SNOOZE_PREFIX).toLongOrNull()
            val at = prefs.getString(key, null)?.substringBefore('|')?.toLongOrNull()
            if (id == null || at == null || at < now - GRACE_MS) prefs.edit().remove(key).commit()
            else setAlarm(at, snoozeAlarm(id))
        }
    }

    private fun setAlarm(at: Long, target: PendingIntent) {
        val exact = Build.VERSION.SDK_INT < 31 || alarms.canScheduleExactAlarms()
        try {
            if (exact) alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, target)
            else alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, target)
        } catch (_: SecurityException) { // The permission can be revoked between the check and the call.
            alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, target)
        }
    }

    private fun broadcast(action: String, habitId: Long = 0, edit: Intent.() -> Unit = {}): PendingIntent =
        PendingIntent.getBroadcast(context, 0, Intent(context, ReminderActionReceiver::class.java).setAction(action)
            .setData(Uri.parse("trackermaster://habit-reminder/$habitId")).putExtra(EXTRA_HABIT, habitId).apply(edit),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    private fun reminderAlarm(at: Long) = broadcast(ACTION_REMIND) { putExtra(EXTRA_AT, at) }
    private fun snoozeAlarm(habitId: Long) = broadcast(ACTION_SNOOZE_DUE, habitId)

    private fun dismiss(habitId: Long) = NotificationManagerCompat.from(context).cancel(TAG_HABIT, habitId.toInt())

    @SuppressLint("MissingPermission")
    private fun notify(habit: Habit, day: LocalDate) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, context.getString(R.string.reminder_channel),
            NotificationManager.IMPORTANCE_DEFAULT))
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED) return
        val open = PendingIntent.getActivity(context, 4600, Intent(context, MainActivity::class.java).putExtra("tab", "habits")
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        fun base() = NotificationCompat.Builder(context, CHANNEL).setSmallIcon(android.R.drawable.ic_popup_reminder)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
        val builder = base().setContentTitle(context.getString(R.string.reminder_title, habit.name))
            .setContentText(context.getString(R.string.reminder_body))
            .setContentIntent(open).setAutoCancel(true)
            // The lock screen hides which habit it is.
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(base().setContentTitle(context.getString(R.string.reminder_private)).build())
        // Counters, timers and checklists need their real progress, so they open the app instead.
        if (habit.progressType == ProgressType.CHECKBOX) builder.addAction(0, context.getString(R.string.mark_done),
            broadcast(ACTION_DONE, habit.id) { putExtra(EXTRA_DAY, day.toEpochDay()) })
        builder.addAction(0, context.getString(R.string.snooze),
            broadcast(ACTION_SNOOZE, habit.id) { putExtra(EXTRA_DAY, day.toEpochDay()) })
        manager.notify(TAG_HABIT, habit.id.toInt(), builder.build())
    }

    companion object {
        const val TAG_HABIT = "habit_reminder"
        const val EXTRA_HABIT = "habit_id"
        const val EXTRA_DAY = "epoch_day"
        const val EXTRA_AT = "at"
        const val ACTION_REMIND = "com.trackermaster.REMIND"
        const val ACTION_DONE = "com.trackermaster.DONE"
        const val ACTION_SNOOZE = "com.trackermaster.SNOOZE"
        const val ACTION_SNOOZE_DUE = "com.trackermaster.SNOOZE_DUE"
        const val SNOOZE_MS = 15 * 60_000L
        /** Older reminders are dropped: a notice hours late only confuses. */
        const val GRACE_MS = 60 * 60_000L
        internal const val TAG = "HabitReminders"
        private const val CHANNEL = "habit_reminders"
        private const val KEY_PENDING = "pending_at"
        private const val KEY_HANDLED = "handled_at"
        private const val SNOOZE_PREFIX = "snooze_"
    }
}

class ReminderActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val reminders = (context.applicationContext as? TrackermasterApp)?.habitReminders ?: return
        val habitId = intent.getLongExtra(HabitReminders.EXTRA_HABIT, 0)
        val day = intent.getLongExtra(HabitReminders.EXTRA_DAY, Long.MIN_VALUE)
        val pending = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                when (intent.action) {
                    HabitReminders.ACTION_REMIND -> reminders.fire(intent.getLongExtra(HabitReminders.EXTRA_AT, 0))
                    HabitReminders.ACTION_DONE -> if (day != Long.MIN_VALUE) reminders.complete(habitId, LocalDate.ofEpochDay(day))
                    HabitReminders.ACTION_SNOOZE -> if (day != Long.MIN_VALUE) reminders.snooze(habitId, LocalDate.ofEpochDay(day))
                    HabitReminders.ACTION_SNOOZE_DUE -> reminders.fireSnooze(habitId)
                    Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED -> reminders.sync(clockChanged = true)
                    Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED,
                    AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED -> reminders.sync()
                }
            } catch (e: Exception) {
                Log.w(HabitReminders.TAG, "Reminder action failed", e)
            } finally {
                pending.finish()
            }
        }
    }
}
