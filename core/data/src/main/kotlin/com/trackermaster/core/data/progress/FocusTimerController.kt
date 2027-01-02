package com.trackermaster.core.data.progress

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import dagger.hilt.android.qualifiers.ApplicationContext
import com.trackermaster.core.domain.model.FocusActivity
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow

object FocusTimerSignals {
    val error=MutableStateFlow(false)
    val running=MutableStateFlow(false)
}

class FocusTimerController @Inject constructor(@ApplicationContext private val context: Context) {
    fun send(command: String, category: String? = null, minutes: Int = 0, habitId: Long? = null, activity: FocusActivity? = null) {
        context.startForegroundService(Intent(command).apply {
            component=ComponentName(context.packageName,"com.trackermaster.app.focus.FocusTimerService")
            putExtra("category",category);putExtra("minutes",minutes)
            habitId?.let { putExtra("habit_id",it) }
            activity?.let {
                putExtra("activity_key", it.key)
                putExtra("agenda_day", it.day.toString())
                putExtra("activity_estimate", it.estimateMinutes)
                putExtra("activity_reserved", it.reservedMinutes)
            }
        })
    }
    companion object {
        const val START="com.trackermaster.focus.START"
        const val PAUSE="com.trackermaster.focus.PAUSE"
        const val RESUME="com.trackermaster.focus.RESUME"
        const val STOP="com.trackermaster.focus.STOP"
        const val DISMISS_ALARM="com.trackermaster.focus.DISMISS_ALARM"
        const val RECOVER="com.trackermaster.focus.RECOVER"
    }
}
