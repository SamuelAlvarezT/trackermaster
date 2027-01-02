package com.trackermaster.app.reminder

import android.Manifest
import android.app.AlarmManager
import android.app.Application
import android.app.NotificationManager
import androidx.test.core.app.ApplicationProvider
import com.trackermaster.core.data.progress.ProgressClock
import com.trackermaster.core.data.repository.HabitRepository
import com.trackermaster.core.domain.habits.HabitEvent
import com.trackermaster.core.domain.habits.HabitScheduleVersion
import com.trackermaster.core.domain.model.Habit
import com.trackermaster.core.domain.model.HabitLog
import com.trackermaster.core.domain.model.ProgressType
import com.trackermaster.core.domain.model.ScheduleType
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.ZoneId

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class HabitRemindersTest {
    private val zone = ZoneId.of("America/Bogota")
    private val day = LocalDate.of(2027, 1, 4)
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val habit = Habit(id = 7, name = "Leer", progressType = ProgressType.CHECKBOX, scheduleType = ScheduleType.DAILY,
        reminderHour = 8, reminderMinute = 0, createdEpochDay = 0)
    private val active = MutableStateFlow(listOf(habit))
    private var log: HabitLog? = null
    private var now = at(7)
    private val repo = mock(HabitRepository::class.java)
    private val reminders = HabitReminders(context, repo, object : ProgressClock(context) {
        override fun wallMs() = now
        override fun zone() = this@HabitRemindersTest.zone
    })

    private fun at(hour: Int, minute: Int = 0, date: LocalDate = day) = date.atTime(hour, minute).atZone(zone).toInstant().toEpochMilli()
    private fun alarmTimes() = shadowOf(context.getSystemService(AlarmManager::class.java)).scheduledAlarms.map { it.triggerAtMs }
    private fun shown() = shadowOf(context.getSystemService(NotificationManager::class.java)).allNotifications

    @Before fun setup() {
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        `when`(repo.observeActiveHabits()).thenReturn(active)
        `when`(repo.observeEvents()).thenReturn(flowOf(emptyList<HabitEvent>()))
        `when`(repo.observeScheduleHistory()).thenReturn(flowOf(emptyList<HabitScheduleVersion>()))
        `when`(repo.observeTodayHabits(day)).thenAnswer { flowOf(listOf(habit to log)) }
    }

    @Test fun schedulesTheNextReminderAndCancelsItWhenRemoved() = runTest {
        reminders.sync()
        assertEquals(listOf(at(8)), alarmTimes())
        active.value = listOf(habit.copy(reminderHour = null, reminderMinute = null))
        reminders.sync()
        assertEquals(emptyList<Long>(), alarmTimes())
    }

    @Test fun deliversOnceAndMovesToTheNextDay() = runTest {
        reminders.sync()
        now = at(8)
        reminders.fire(at(8))
        reminders.fire(at(8))
        assertEquals(1, shown().size)
        assertEquals(2, shown().single().actions.size)
        assertEquals(listOf(at(8, date = day.plusDays(1))), alarmTimes())
    }

    @Test fun completedHabitStaysSilent() = runTest {
        log = HabitLog(habitId = 7, date = day, completed = true, value = 1)
        now = at(8)
        reminders.fire(at(8))
        assertEquals(0, shown().size)
    }

    @Test fun openingTheAppKeepsADelayedReminder() = runTest {
        reminders.sync()
        now = at(8, 5)
        reminders.sync()
        assertEquals(listOf(at(8)), alarmTimes())
    }

    @Test fun reminderHoursLateIsDropped() = runTest {
        now = at(11)
        reminders.fire(at(8))
        assertEquals(0, shown().size)
    }

    @Test fun snoozeReturnsAfterFifteenMinutes() = runTest {
        `when`(repo.getHabit(7)).thenReturn(habit)
        now = at(8)
        reminders.fire(at(8))
        reminders.snooze(7, day)
        assertEquals(0, shown().size)
        assertEquals(true, at(8, 15) in alarmTimes())
        now = at(8, 15)
        reminders.fireSnooze(7)
        assertEquals(1, shown().size)
    }

    @Test fun doneRecordsTheReminderDay() = runTest {
        `when`(repo.getHabit(7)).thenReturn(habit)
        reminders.complete(7, day)
        verify(repo).completeDayWithUndo(habit, day)
    }
}
