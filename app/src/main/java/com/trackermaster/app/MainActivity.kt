package com.trackermaster.app

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.trackermaster.app.navigation.Routes
import com.trackermaster.app.onboarding.OnboardingScreen
import com.trackermaster.app.security.BiometricGate
import com.trackermaster.app.ui.DashboardScreen
import com.trackermaster.core.data.settings.SettingsRepository
import com.trackermaster.core.domain.model.BackupFrequency
import com.trackermaster.core.ui.theme.TrackermasterTheme
import com.trackermaster.feature.backup.BackupManager
import com.trackermaster.feature.expense.ExpenseScreen
import com.trackermaster.feature.focus.FocusScreen
import com.trackermaster.feature.habits.AchievementsScreen
import com.trackermaster.feature.habits.HabitsScreen
import com.trackermaster.feature.insights.InsightsScreen
import com.trackermaster.feature.journal.JournalScreen
import com.trackermaster.feature.mood.MoodCalendarScreen
import com.trackermaster.feature.settings.SettingsScreen
import com.trackermaster.app.lockscreen.DefumblrLockScreenService
import com.trackermaster.app.tasks.TasksScreen
import dagger.hilt.android.AndroidEntryPoint
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.collect
import com.trackermaster.core.data.unlock.*
import com.trackermaster.core.data.progress.*
import kotlinx.coroutines.launch
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : FragmentActivity() {

    private var requestedTab by mutableStateOf<String?>(null)
    private var focusConfirmStop by mutableStateOf(false)
    private var navigationRequest by mutableIntStateOf(0)
    private var autoToken by mutableStateOf<String?>(null)
    private var quickEntry by mutableStateOf<String?>(null)
    private var quickToken by mutableStateOf("")
    private var activityResumed by mutableStateOf(false)
    private var windowFocused by mutableStateOf(false)

    @Inject lateinit var settingsRepository: SettingsRepository
    @Inject lateinit var unlockStore: UnlockLaunchStore
    @Inject lateinit var unlockController: UnlockMonitorController
    @Inject lateinit var focusProgress: FocusProgressRepository
    @Inject lateinit var focusAlarmStore: FocusAlarmStore
    @Inject lateinit var focusController: FocusTimerController
    @Inject lateinit var backupManager: BackupManager
    @Inject lateinit var lifeReviews: com.trackermaster.core.data.insights.LifeReviews
    @Inject lateinit var sleepHistory: com.trackermaster.core.data.insights.SleepHistory
    @Inject lateinit var healthSleep: com.trackermaster.core.data.insights.HealthSleepImporter
    @Inject lateinit var taskAssistant: com.trackermaster.core.data.insights.TaskAssistant
    @Inject lateinit var cloudSync: com.trackermaster.core.data.sync.CloudSyncManager
    @Inject lateinit var plannerRepository: com.trackermaster.core.data.sync.PlannerRepository
    @Inject lateinit var habitRepo: com.trackermaster.core.data.repository.HabitRepository
    private var alarmUiJob: kotlinx.coroutines.Job? = null
    private var reviewJob: kotlinx.coroutines.Job? = null
    private var plannerSyncJob: kotlinx.coroutines.Job? = null

    override fun onStart() {
        super.onStart()
        alarmUiJob?.cancel()
        alarmUiJob = lifecycleScope.launch {
            this@MainActivity.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                focusAlarmStore.state.map { it.activeSessionId }.distinctUntilChanged().collect { id ->
                    if(id>0) {
                        val focus=focusProgress.checkpoint()
                        val title=focus.habitId?.let { habitRepo.getHabit(it)?.name } ?: focus.category.name
                        startActivity(Intent(this@MainActivity,com.trackermaster.app.focus.FocusAlarmActivity::class.java)
                            .putExtra("session",id).putExtra("title",title))
                    }
                }
            }
        }
        cloudSync.foreground(true)
        plannerSyncJob?.cancel()
        plannerSyncJob = lifecycleScope.launch {
            while (true) {
                val status = cloudSync.status.value
                if (status.signedIn && status.lastCompletedAt > 0L) {
                    try {
                        plannerRepository.syncChoices()
                    } catch (cancelled: kotlinx.coroutines.CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        android.util.Log.w("Agenda", "Reintento de sincronización de elecciones pendiente")
                    }
                }
                kotlinx.coroutines.delay(4_000)
            }
        }
        lifecycleScope.launch {
            try {
                healthSleep.refresh()
            } catch (_: kotlinx.coroutines.TimeoutCancellationException) {
                android.util.Log.w("HealthSleep", "Health Connect no respondió")
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                android.util.Log.w("HealthSleep", "No se pudo importar el sueño de Health Connect")
            }
        }
        reviewJob = lifecycleScope.launch {
            try {
                sleepHistory.refresh()
                lifeReviews.weeklyReview()?.let {
                    notifyWeeklyReview(it.id)
                    taskAssistant.prepareGoals(it)
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                android.util.Log.w("WeeklyReview", "No se pudo actualizar la revisión semanal")
            }
        }
        lifecycleScope.launch {
            try {
                taskAssistant.prepareTasks()
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                taskAssistant.status.value = failure.message ?: "La revisión de tareas sigue pendiente"
            }
        }
        lifecycleScope.launch {
            if(unlockStore.settings.first().enabled && !UnlockMonitorSignals.running.value) unlockController.start()
            val focus=focusProgress.checkpoint()
            val alarm = focusAlarmStore.state.first()
            val recover = focus.status in listOf(com.trackermaster.core.domain.focus.FocusRunStatus.RUNNING, com.trackermaster.core.domain.focus.FocusRunStatus.PAUSED) ||
                (focus.status == com.trackermaster.core.domain.focus.FocusRunStatus.COMPLETED && alarm.dismissedSessionId != focus.sessionId &&
                    (alarm.armedSessionId == focus.sessionId || (alarm.pendingStartAfter?.let { focus.sessionId > it } == true)))
            if (recover && !FocusTimerSignals.running.value) runCatching { focusController.send(FocusTimerController.RECOVER) }
        }
    }

    override fun onStop() {
        alarmUiJob?.cancel()
        reviewJob?.cancel()
        plannerSyncJob?.cancel()
        cloudSync.foreground(false)
        super.onStop()
    }

    @android.annotation.SuppressLint("MissingPermission")
    private fun notifyWeeklyReview(id: String) {
        val notifications = androidx.core.app.NotificationManagerCompat.from(this)
        if (!notifications.areNotificationsEnabled()) return
        if (android.os.Build.VERSION.SDK_INT >= 33 && androidx.core.content.ContextCompat.checkSelfPermission(
                this, android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) return
        val channel = "weekly_review"
        val manager = getSystemService(android.app.NotificationManager::class.java)
        manager.createNotificationChannel(android.app.NotificationChannel(channel, "Revisión semanal", android.app.NotificationManager.IMPORTANCE_DEFAULT))
        if (manager.getNotificationChannel(channel)?.importance == android.app.NotificationManager.IMPORTANCE_NONE) return
        val delivered = getSharedPreferences(channel, MODE_PRIVATE)
        if (delivered.getString("last", null) == id) return
        val open = android.app.PendingIntent.getActivity(this, 82, Intent(this, MainActivity::class.java)
            .putExtra("tab","review/$id").addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE)
        notifications.notify(2082, androidx.core.app.NotificationCompat.Builder(this,channel)
            .setSmallIcon(android.R.drawable.ic_menu_today).setContentTitle("Tu revisión semanal está lista")
            .setContentText("Consulta los últimos siete días en TrackMaster.")
            .setContentIntent(open).setAutoCancel(true).setOnlyAlertOnce(true).build())
        delivered.edit().putString("last",id).apply()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handleShareIntent(intent)
        requestedTab = intent?.getStringExtra("tab")
        focusConfirmStop = intent?.getBooleanExtra("focus_confirm_stop", false) == true
        autoToken = intent?.getStringExtra(UnlockLaunchStore.EXTRA_TOKEN)
        quickEntry=intent?.getStringExtra("money_quick_entry")
        quickToken=savedInstanceState?.getString("money_widget_token") ?: java.util.UUID.randomUUID().toString()

        lifecycleScope.launch {
            val settings = settingsRepository.settings.first()
            if (settings.defumblrEnabled && !unlockStore.settings.first().enabled) {
                startDefumblrLockScreenService()
            }
            if (shouldRunBackup(settings.backupFrequency, settings.lastBackupAtMillis)) {
                runCatching {
                    backupManager.exportLocalZip()
                    settingsRepository.setLastBackupAtMillis(System.currentTimeMillis())
                }
            }
        }

        setContent {
            val settings by remember { settingsRepository.settings.map<com.trackermaster.core.domain.model.AppSettings,com.trackermaster.core.domain.model.AppSettings?> { it } }
                .collectAsStateWithLifecycle(initialValue=null)
            val loaded=settings
            if(loaded==null) {
                TrackermasterTheme(com.trackermaster.core.domain.model.ThemeMode.DARK,0) {
                    Surface(Modifier.fillMaxSize()) { Box(contentAlignment=androidx.compose.ui.Alignment.Center) { CircularProgressIndicator() } }
                }
            } else {
                var unlocked by remember(loaded.biometricEnabled,navigationRequest) { mutableStateOf(!loaded.biometricEnabled) }
                val rootState=rememberSaveableStateHolder()
                TrackermasterTheme(loaded.themeMode,loaded.accentIndex,loaded.turquoiseEnabled) {
                    com.trackermaster.core.ui.LocalizedAppContent(loaded.localeTag) {
                    if(!unlocked && loaded.biometricEnabled) BiometricGate(activity=this,onUnlocked={unlocked=true})
                    else if(!loaded.onboardingComplete) OnboardingScreen(onComplete={
                        lifecycleScope.launch { settingsRepository.setOnboardingComplete() }
                    })
                    else rootState.SaveableStateProvider("authenticated-root") { TrackermasterRoot(startTab=requestedTab ?: loaded.initialSection,navigationRequest=navigationRequest,
                        focusConfirmStop=focusConfirmStop,onFocusStopConsumed={focusConfirmStop=false;intent?.removeExtra("focus_confirm_stop")},
                        quickEntry=quickEntry,quickToken=quickToken,onQuickConsumed={quickEntry=null;intent?.removeExtra("money_quick_entry")},
                        canAcknowledge=activityResumed && windowFocused,onDestinationReady={ route -> acknowledgeAutomaticOpening(route) })
                    }
                    }
                }
            }
        }
    }

    private fun acknowledgeAutomaticOpening(route: String) {
        val token=autoToken ?: return
        if(!activityResumed || !windowFocused || getSystemService(android.app.KeyguardManager::class.java).isKeyguardLocked) return
        lifecycleScope.launch {
            if(unlockStore.acknowledge(token,route)) {
                unlockController.clearFallback()
                if(autoToken==token) autoToken=null
            }
        }
    }

    private fun startDefumblrLockScreenService() {
        try {
            val serviceIntent = Intent(this, DefumblrLockScreenService::class.java)
            startForegroundService(serviceIntent)
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        requestedTab = intent.getStringExtra("tab")
        focusConfirmStop = intent.getBooleanExtra("focus_confirm_stop", false)
        autoToken = intent.getStringExtra(UnlockLaunchStore.EXTRA_TOKEN)
        quickEntry=intent.getStringExtra("money_quick_entry")
        quickToken=java.util.UUID.randomUUID().toString()
        navigationRequest++
        handleShareIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        activityResumed=true
        autoToken?.let { token -> lifecycleScope.launch {
            if(!getSystemService(android.app.KeyguardManager::class.java).isKeyguardLocked) unlockStore.visible(token)
        } }
        lifecycleScope.launch { settingsRepository.setAppWasOpenBeforeScreenOff(true) }
    }

    override fun onPause() { activityResumed=false;super.onPause() }
    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("money_widget_token",quickToken)
        super.onSaveInstanceState(outState)
    }
    override fun onWindowFocusChanged(hasFocus: Boolean) { super.onWindowFocusChanged(hasFocus);windowFocused=hasFocus }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        lifecycleScope.launch { settingsRepository.setAppWasOpenBeforeScreenOff(false) }
    }

    private fun handleShareIntent(intent: Intent?) {
        if (intent?.action != Intent.ACTION_SEND) return
        val text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
        @Suppress("DEPRECATION")
        val image = intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
        if (!text.isNullOrBlank() || image != null) {
            ShareIntentHandler.update(SharedContent(text = text, imageUri = image, subject = intent.getStringExtra(Intent.EXTRA_SUBJECT)))
        }
    }

    private fun shouldRunBackup(frequency: BackupFrequency, lastBackupAtMillis: Long): Boolean {
        if (frequency == BackupFrequency.APP_START) return true
        if (lastBackupAtMillis == 0L) return true
        val elapsed = System.currentTimeMillis() - lastBackupAtMillis
        val dayMillis = 24L * 60L * 60L * 1000L
        return elapsed >= when (frequency) {
            BackupFrequency.APP_START -> 0L
            BackupFrequency.DAILY -> dayMillis
            BackupFrequency.WEEKLY -> dayMillis * 7L
            BackupFrequency.MONTHLY -> dayMillis * 30L
        }
    }
}

@Composable
fun TrackermasterRoot(startTab: String? = null, navigationRequest: Int = 0, canAcknowledge: Boolean = false,
    focusConfirmStop: Boolean = false, onFocusStopConsumed: () -> Unit = {},
    quickEntry: String? = null,quickToken: String="",onQuickConsumed: ()->Unit={},onDestinationReady: (String)->Unit = {}) {
    val navController = rememberNavController()
    val navBackStack by navController.currentBackStackEntryAsState()
    val currentRoute = navBackStack?.destination?.route?.substringBefore('?')
    val sharedContent by ShareIntentHandler.sharedContent.collectAsStateWithLifecycle()
    var readingExcerpt by remember { mutableStateOf<SharedContent?>(null) }

    LaunchedEffect(startTab, navigationRequest) {
        when (startTab) {
            "home" -> navController.navigate(Routes.Home.route) { launchSingleTop=true }
            "unrecorded" -> navController.navigate("unrecorded") { launchSingleTop=true }
            "habits" -> navController.navigate(Routes.Habits.route) { launchSingleTop=true }
            "tasks" -> navController.navigate(Routes.Tasks.route) { launchSingleTop=true }
            "mood" -> navController.navigate(Routes.Journal.route) { launchSingleTop=true }
            "expense" -> navController.navigate(Routes.Expense.route) { launchSingleTop=true }
            "focus" -> if (currentRoute != Routes.Focus.route) navController.navigate(Routes.Focus.route) { launchSingleTop=true }
            "journal" -> navController.navigate(Routes.Journal.route) { launchSingleTop=true }
            "insights" -> navController.navigate(Routes.Insights.route) { launchSingleTop=true }
            else -> if (startTab?.matches(Regex("review/weekly-[0-9]{4}-[0-9]{2}-[0-9]{2}")) == true) {
                navController.navigate(startTab) { launchSingleTop=true }
            }
        }
    }

    LaunchedEffect(currentRoute,navigationRequest,canAcknowledge,startTab) {
        if(canAcknowledge && currentRoute==startTab?.substringBefore('?')) currentRoute?.let(onDestinationReady)
    }

    val bottomItems = listOf(
        Routes.Home to Icons.Default.Home,
        Routes.Habits to Icons.Default.CheckCircle,
        Routes.Tasks to Icons.AutoMirrored.Filled.List,
        Routes.Expense to Icons.Default.AccountBalance,
        Routes.Focus to Icons.Default.Timer,
        Routes.Journal to Icons.AutoMirrored.Filled.MenuBook,
    )

    Scaffold(
        bottomBar = {
            if (currentRoute in bottomItems.map { it.first.route }) {
                NavigationBar {
                    bottomItems.forEach { (route, icon) ->
                        NavigationBarItem(
                            selected = currentRoute == route.route,
                            onClick = { navController.navigate(route.route) { launchSingleTop = true } },
                            icon = { Icon(icon, contentDescription = route.label) },
                            label = { Text(route.label, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis) },
                        )
                    }
                }
            }
        },
    ) { padding ->
        NavHost(
            navController,
            startDestination = Routes.Home.route,
            modifier = Modifier.padding(padding).consumeWindowInsets(padding),
        ) {
            composable(Routes.Home.route) { DashboardScreen(onNavigate = { navController.navigate(it) }) }
            composable(Routes.Habits.route+"?habitId={habitId}",arguments=listOf(androidx.navigation.navArgument("habitId") {
                type=androidx.navigation.NavType.StringType;nullable=true;defaultValue=null
            })) { entry -> HabitsScreen(openHabitId=entry.arguments?.getString("habitId")?.toLongOrNull(),
                onRead = { id -> navController.navigate("reading?habit=$id") }) }
            composable("habit_history/{habitId}/{day}") { entry ->
                val id = entry.arguments?.getString("habitId")?.toLongOrNull()
                val date = entry.arguments?.getString("day")?.toLongOrNull()?.let(java.time.LocalDate::ofEpochDay)
                HabitsScreen(openHabitId = id, initialCalendarDate = date)
            }
            composable(Routes.Tasks.route + "?taskId={taskId}", arguments = listOf(androidx.navigation.navArgument("taskId") {
                type = androidx.navigation.NavType.StringType; nullable = true; defaultValue = null
            })) { entry -> TasksScreen(initialTaskId = entry.arguments?.getString("taskId")?.toLongOrNull(),
                onFocus = { activity ->
                    val title = android.net.Uri.encode(activity.title.take(250))
                    navController.navigate("focus_agenda/${activity.key}/${activity.day}/${activity.estimateMinutes}/${activity.reservedMinutes}?title=$title")
                }, onPlanningReview = { navController.navigate("planning_reviews") }) }
            composable(Routes.Mood.route) { JournalScreen() }
            composable(Routes.Expense.route) { ExpenseScreen(quickEntry=quickEntry,quickToken=quickToken,onQuickConsumed=onQuickConsumed) }
            composable("unrecorded") { com.trackermaster.app.ui.UnrecordedHabitsScreen(onFocus = { id -> navController.navigate("focus?habitId=$id") }, onBack = { navController.navigate(Routes.Home.route) { launchSingleTop = true } }, onHistory = { id, day -> navController.navigate("habit_history/$id/$day") }) }
            composable(Routes.Focus.route + "?habitId={habitId}", arguments = listOf(androidx.navigation.navArgument("habitId") {
                type = androidx.navigation.NavType.StringType; nullable = true; defaultValue = null
            })) { entry -> FocusScreen(onStatistics={navController.navigate("focus_insights")}, initialHabitId=entry.arguments?.getString("habitId")?.toLongOrNull(), confirmStopRequest=focusConfirmStop, onStopRequestConsumed=onFocusStopConsumed) }
            composable("focus_agenda/{activity}/{day}/{estimate}/{reserved}?title={title}",
                arguments = listOf("activity", "day", "estimate", "reserved", "title").map { name ->
                    androidx.navigation.navArgument(name) { type = androidx.navigation.NavType.StringType }
                }) { entry ->
                val arguments = checkNotNull(entry.arguments)
                val activity = com.trackermaster.core.domain.model.FocusActivity(
                    checkNotNull(arguments.getString("activity")), arguments.getString("title").orEmpty(),
                    java.time.LocalDate.parse(checkNotNull(arguments.getString("day"))),
                    checkNotNull(arguments.getString("estimate")).toInt(), checkNotNull(arguments.getString("reserved")).toInt(),
                )
                FocusScreen(onStatistics = { navController.navigate("focus_insights") }, initialActivity = activity,
                    confirmStopRequest = focusConfirmStop, onStopRequestConsumed = onFocusStopConsumed)
            }
            composable(Routes.Journal.route + "?entryId={entryId}", arguments = listOf(androidx.navigation.navArgument("entryId") {
                type = androidx.navigation.NavType.LongType
                defaultValue = -1L
            })) { entry ->
                JournalScreen(initialEntryId = entry.arguments?.getLong("entryId")?.takeIf { it > 0 })
            }
            composable(Routes.Insights.route) { InsightsScreen(onBack={navController.popBackStack()},
                planningReview = { com.trackermaster.app.tasks.PlanningReviewButton() }) }
            composable("planning_reviews") { InsightsScreen(initialTab=2,onBack={navController.popBackStack()},
                planningReview = { com.trackermaster.app.tasks.PlanningReviewButton() }) }
            composable("goals") { InsightsScreen(initialTab=1,onBack={navController.popBackStack()}) }
            composable("focus_insights") { InsightsScreen(initialFilter="Focus",onBack={navController.popBackStack()}) }
            composable("sleep_insights") { InsightsScreen(initialFilter="Sueño",onBack={navController.popBackStack()}) }
            composable("digital_context") {
                com.trackermaster.app.digitalcontext.DigitalContextScreen(
                    onBack = { navController.popBackStack() },
                    onSleep = { navController.navigate("sleep_insights") },
                    onOpenResult = { kind, id ->
                        val route = when (kind) {
                            "task" -> "${Routes.Tasks.route}?taskId=$id"
                            "habit" -> "${Routes.Habits.route}?habitId=$id"
                            else -> "${Routes.Journal.route}?entryId=$id"
                        }
                        navController.navigate(route)
                    },
                )
            }
            composable("reading?habit={habit}", arguments=listOf(androidx.navigation.navArgument("habit") {
                type=androidx.navigation.NavType.StringType; nullable=true; defaultValue=null
            })) { entry ->
                com.trackermaster.app.reading.ReadingScreen(onBack={navController.popBackStack()},
                    requestedHabit=entry.arguments?.getString("habit")?.toLongOrNull(),
                    excerpt=readingExcerpt, onExcerptConsumed={readingExcerpt=null})
            }
            composable("review/{id}") { entry ->
                InsightsScreen(initialTab=2,onBack={navController.popBackStack()},reviewId=entry.arguments?.getString("id"))
            }
            composable(Routes.Settings.route) { SettingsScreen() }
            composable(Routes.MoodCalendar.route) { MoodCalendarScreen() }
            composable(Routes.Achievements.route) { AchievementsScreen() }
        }
    }
    sharedContent?.let { content ->
        AlertDialog(
            onDismissRequest = { ShareIntentHandler.clear() },
            title = { Text("Import shared item") },
            text = {
                Column {
                    Text(content.text?.take(600) ?: content.imageUri?.toString().orEmpty())
                    if (!content.text.isNullOrBlank()) TextButton({
                        readingExcerpt = content
                        ShareIntentHandler.clear()
                        navController.navigate("reading") { launchSingleTop = true }
                    }) { Text("Guardar cita en Biblioteca") }
                }
            },
            confirmButton = {
                TextButton({
                    navController.navigate(Routes.Expense.route) { launchSingleTop = true }
                    ShareIntentHandler.clear()
                }) { Text("Log Expense") }
            },
            dismissButton = {
                TextButton({
                    navController.navigate(Routes.Journal.route) { launchSingleTop = true }
                    ShareIntentHandler.clear()
                }) { Text("Add to Journal") }
            },
        )
    }
}
