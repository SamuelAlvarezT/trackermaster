package com.trackermaster.app.focus

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Alignment
import com.trackermaster.core.data.settings.SettingsRepository
import com.trackermaster.core.domain.model.AppSettings
import com.trackermaster.core.ui.theme.TrackermasterTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import com.trackermaster.core.data.progress.*
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.collect
import javax.inject.Inject

@AndroidEntryPoint
class FocusAlarmActivity:ComponentActivity() {
 @Inject lateinit var alarms:FocusAlarmStore
 @Inject lateinit var controller:FocusTimerController
 @Inject lateinit var settings:SettingsRepository
 override fun onCreate(savedInstanceState:Bundle?) {
    super.onCreate(savedInstanceState)
    window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    if(android.os.Build.VERSION.SDK_INT>=27) { setShowWhenLocked(true);setTurnScreenOn(true) }
    else window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
    val session=intent.getLongExtra("session",0)
    lifecycleScope.launch { alarms.state.collect { if(it.activeSessionId!=session || session==0L) finish() } }
    setContent {
      val preferences by settings.settings.collectAsStateWithLifecycle(AppSettings())
      TrackermasterTheme(preferences.themeMode,preferences.accentIndex,preferences.turquoiseEnabled) {
        BackHandler {}
        Surface(Modifier.fillMaxSize()) {
           Column(Modifier.fillMaxSize().padding(32.dp),verticalArrangement=Arrangement.Center,horizontalAlignment=Alignment.CenterHorizontally) {
              Text("Focus",style=MaterialTheme.typography.headlineMedium)
              Spacer(Modifier.height(18.dp))
              Text(intent.getStringExtra("title") ?: "Focus",style=MaterialTheme.typography.headlineLarge)
              Text("Sesión finalizada",style=MaterialTheme.typography.titleMedium)
              Spacer(Modifier.height(40.dp))
              Button(onClick={controller.send(FocusTimerController.DISMISS_ALARM)},modifier=Modifier.fillMaxWidth()) { Text("Apagar alarma") }
           }
        }
      }
    }
 }
}
