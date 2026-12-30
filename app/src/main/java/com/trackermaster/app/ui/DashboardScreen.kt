package com.trackermaster.app.ui



import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material.icons.filled.Analytics
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.EditNote
import androidx.compose.material.icons.filled.Payments
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.TaskAlt
import androidx.compose.material3.*
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.foundation.lazy.items
import java.time.LocalDate
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import com.trackermaster.core.domain.money.formatBalances
import com.trackermaster.core.data.money.MoneyPreferences
import com.trackermaster.core.data.money.MoneyPreferencesRepository
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.trackermaster.app.R
import com.trackermaster.app.navigation.Routes
import com.trackermaster.core.data.repository.DashboardRepository
import com.trackermaster.core.data.repository.TaskRepository
import com.trackermaster.core.data.settings.SettingsRepository
import com.trackermaster.core.domain.model.AppSettings
import com.trackermaster.core.domain.model.DashboardSummary
import com.trackermaster.core.ui.components.TrackerCard
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.*
import javax.inject.Inject

@HiltViewModel
class DashboardViewModel @Inject constructor(
    val benefitsCloud: com.trackermaster.core.data.sync.CloudSyncManager,
    repo: DashboardRepository,
    taskRepo: TaskRepository,
    settingsRepo: SettingsRepository,
    moneyPreferencesRepo: MoneyPreferencesRepository,
    habitRepository: com.trackermaster.core.data.repository.HabitRepository,
    private val lifeRepository: com.trackermaster.core.data.insights.LifeRepository,
    val sleep: com.trackermaster.core.data.insights.SleepHistory,
) : ViewModel() {
    fun daySummary(day: LocalDate)=lifeRepository.daySummary(day)
    val pendingHabits=habitRepository.observePendingHabits().map { PendingHabitsUiState(loading=false,habits=it) }
        .catch { emit(PendingHabitsUiState(loading=false,error=true)) }
        .stateIn(viewModelScope,SharingStarted.WhileSubscribed(5000),PendingHabitsUiState())
    val unrecordedDays = habitRepository.observeUnrecordedDays().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val summary = repo.observeSummary().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), DashboardSummary(0, 0, null, 0.0, 0, 0))
    val pendingTasksCount = taskRepo.observeTasks().map { list -> list.count { !it.completed } }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)
    val moneyPreferences = moneyPreferencesRepo.preferences.catch { emit(MoneyPreferences(hideAmounts = true)) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, MoneyPreferences(hideAmounts = true))
    val settings = settingsRepo.settings.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), AppSettings())
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DashboardScreen(
    onNavigate: (String) -> Unit,
    vm: DashboardViewModel = hiltViewModel(),
) {
    val summary by vm.summary.collectAsStateWithLifecycle()
    val nights by vm.sleep.nights.collectAsStateWithLifecycle()
    val pendingTasks by vm.pendingTasksCount.collectAsStateWithLifecycle()
    val unrecordedDays by vm.unrecordedDays.collectAsStateWithLifecycle()
    val pendingHabits by vm.pendingHabits.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val moneyPreferences by vm.moneyPreferences.collectAsStateWithLifecycle()
    val moneyLocale = remember(settings.localeTag) { java.util.Locale.forLanguageTag(settings.localeTag) }
    val context = LocalContext.current
    val sleepCard: @Composable () -> Unit = {
        SleepCard(nights[LocalDate.now()], vm.sleep, vm.benefitsCloud, onNavigate)
    }
    val configuration = LocalConfiguration.current
    val moneyContext = remember(context, configuration, moneyLocale) {
        context.createConfigurationContext(android.content.res.Configuration(configuration).apply { setLocale(moneyLocale) })
    }
    val moneyBalance = if (moneyPreferences.hideAmounts) moneyContext.getString(R.string.money_balance_hidden)
        else summary.balancesByCurrency.formatBalances(moneyLocale)
    var dateSelector by remember { mutableStateOf(false) }
    var dateText by remember { mutableStateOf(LocalDate.now().toString()) }
    var selectedDay by remember { mutableStateOf<LocalDate?>(null) }
    Scaffold(
        contentWindowInsets = WindowInsets(0,0,0,0),
        topBar = {
            TopAppBar(
                title = { Column(Modifier.heightIn(min=48.dp).clickable {dateSelector=true},verticalArrangement=Arrangement.Center) {
                    Text(stringResource(R.string.app_name),maxLines=1,style=MaterialTheme.typography.titleMedium)
                    Text("${LocalDate.now()} ▾",style=MaterialTheme.typography.labelMedium)
                } },
                actions = {
                    IconButton({ onNavigate("goals") }) { Icon(Icons.Default.Flag, "Objetivos y planes") }
                    IconButton({ onNavigate(Routes.Insights.route) }) {
                        Icon(Icons.Default.Analytics, contentDescription = "Estadísticas")
                    }
                    IconButton({ onNavigate(Routes.Settings.route) }) {
                        Icon(Icons.Default.Settings, contentDescription = "Configuración")
                    }
                },
            )
        },
    ) { pad ->
        if (settings.newInterfaceEnabled) {
            ModernDashboardContent(
                summary = summary,
                pendingTasks = pendingTasks,
                pendingHabits = pendingHabits,
                yesterdayUnrecorded = unrecordedDays.count { it.date == LocalDate.now().minusDays(1) },
                moneyBalance = moneyBalance,
                sleepCard = sleepCard,
                benefitsCard = { StudentBenefits(vm.benefitsCloud) },
                onNavigate = onNavigate,
                modifier = Modifier.padding(pad),
            )
            return@Scaffold
        }
        LazyColumn(Modifier.padding(pad).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item { TrackerCard("Biblioteca", "Leer EPUB y PDF", onClick = { onNavigate("reading") }) }
            item { TrackerCard("Contexto digital", "Uso de apps, agenda y voz", onClick = { onNavigate("digital_context") }) }
            item { StudentBenefits(vm.benefitsCloud) }
            item { sleepCard() }
            item { Text(stringResource(R.string.tagline), style = MaterialTheme.typography.bodyLarge) }
            item { Text(stringResource(com.trackermaster.core.ui.R.string.p8_today),style=MaterialTheme.typography.titleMedium) }
            item { val count = unrecordedDays.count { it.date == LocalDate.now().minusDays(1) }
                TrackerCard(title = stringResource(R.string.yesterday_review_title), subtitle = androidx.compose.ui.res.pluralStringResource(R.plurals.yesterday_review_count, count, count), onClick = { onNavigate("unrecorded") }) }
            item { PendingHabitsCard(pendingHabits,{ id -> onNavigate("${Routes.Habits.route}?habitId=$id") }) }
            item {
                TrackerCard(
                    title = stringResource(R.string.tracker_habits),
                    subtitle = "${summary.habitsCompletedToday}/${summary.habitsDueToday} · ${habitTimeLabel(summary)}",
                    onClick = { onNavigate(Routes.Habits.route) },
                )
            }
            item {
                TrackerCard(
                    title = stringResource(R.string.tracker_expense),
                    subtitle = moneyBalance,
                    onClick = { onNavigate(Routes.Expense.route) },
                )
            }
            item {
                TrackerCard(
                    title = stringResource(R.string.tracker_focus),
                    subtitle = stringResource(R.string.focus_score, summary.focusScoreWeek),
                    onClick = { onNavigate(Routes.Focus.route) },
                )
            }
            item {
                TrackerCard(
                    title = stringResource(R.string.tracker_journal),
                    subtitle = stringResource(R.string.journal_streak, summary.journalStreak),
                    onClick = { onNavigate(Routes.Journal.route) },
                )
            }
        }
    }
    if(dateSelector) AlertDialog(onDismissRequest={dateSelector=false},title={Text("Consultar un día")},text={OutlinedTextField(dateText,{dateText=it},label={Text("AAAA-MM-DD")})},
        confirmButton={TextButton({selectedDay=LocalDate.parse(dateText);dateSelector=false},enabled=runCatching {LocalDate.parse(dateText)<=LocalDate.now()}.getOrDefault(false)) {Text("Consultar")}},dismissButton={TextButton({dateSelector=false}) {Text("Cancelar")}})
    selectedDay?.let { day ->
        val daily by remember(day) {vm.daySummary(day)}.collectAsStateWithLifecycle(initialValue=emptyList())
        AlertDialog(onDismissRequest={selectedDay=null},title={Text("Resumen · $day")},text={LazyColumn(verticalArrangement=Arrangement.spacedBy(10.dp)) {
            items(daily.filter { !moneyPreferences.hideAmounts || !it.title.startsWith("Money") }) {metric ->Text("${metric.title}: ${"%.2f".format(metric.value)} ${metric.unit}\n${metric.detail}")}
            if(moneyPreferences.hideAmounts) item {Text(moneyContext.getString(R.string.money_balance_hidden))}
        }},confirmButton={TextButton({selectedDay=null}) {Text("Cerrar")}})
    }
}

@Composable
private fun SleepCard(estimate: com.trackermaster.core.data.insights.SleepEstimate?,
                      history: com.trackermaster.core.data.insights.SleepHistory,
                      cloud: com.trackermaster.core.data.sync.CloudSyncManager, onNavigate: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val googleEnabled by history.googleEnabled.collectAsStateWithLifecycle()
    val subscriptionStatus by history.subscriptionStatus.collectAsStateWithLifecycle()
    val syncEnabled by history.pcSyncEnabled.collectAsStateWithLifecycle()
    val cloudStatus by cloud.status.collectAsStateWithLifecycle()
    val sleepStatus by cloud.sleepStatus.collectAsStateWithLifecycle()
    var editing by remember { mutableStateOf(false) }
    val formatter = java.time.format.DateTimeFormatter.ofPattern("HH:mm").withZone(java.time.ZoneId.systemDefault())
    val permission = android.Manifest.permission.ACTIVITY_RECOGNITION
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) scope.launch { history.setGoogleEnabled(true) }
    }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Horas dormidas anoche", style = MaterialTheme.typography.titleMedium)
            if (estimate != null) {
                val minutes = (estimate.durationMillis / 60_000).toInt()
                Text("${minutes / 60} h ${minutes % 60} min", style = MaterialTheme.typography.headlineSmall)
                LinearProgressIndicator(progress = { (estimate.hours / 11.0).toFloat().coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                val off = formatter.format(java.time.Instant.ofEpochMilli(estimate.lastScreenOff))
                val unlock = formatter.format(java.time.Instant.ofEpochMilli(estimate.firstUnlock))
                val origin = estimate.source.label
                Text("$origin: $off a $unlock", style = MaterialTheme.typography.bodySmall)
                if (estimate.interruptionsMillis > 0) Text("Actividad nocturna: ${estimate.interruptionsMillis / 60_000} min", style = MaterialTheme.typography.bodySmall)
            } else Text("Sin datos suficientes de sueño")
            if (history.available && !history.hasAccess()) TextButton({
                context.startActivity(android.content.Intent(android.provider.Settings.ACTION_USAGE_ACCESS_SETTINGS))
            }) { Text("Activar acceso de uso") }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Sensores de Google", Modifier.weight(1f))
                Switch(checked = googleEnabled, onCheckedChange = { enabled ->
                    if (enabled && android.os.Build.VERSION.SDK_INT >= 29 &&
                        androidx.core.content.ContextCompat.checkSelfPermission(context, permission) != android.content.pm.PackageManager.PERMISSION_GRANTED) launcher.launch(permission)
                    else scope.launch { history.setGoogleEnabled(enabled) }
                })
            }
            Text("Opcional. Usa movimiento y luz para estimar el sueño; no mide fases clínicas.", style = MaterialTheme.typography.bodySmall)
            if (subscriptionStatus.isNotBlank()) Text(subscriptionStatus, style = MaterialTheme.typography.bodySmall)
            if (googleEnabled) TextButton({ scope.launch { history.restoreGoogleSubscription() } }) { Text("Reconectar sensores") }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Sincronizar sueño con TrackMaster PC", Modifier.weight(1f))
                Switch(checked = syncEnabled, onCheckedChange = { enabled ->
                    scope.launch { history.setPcSyncEnabled(enabled) }
                })
            }
            Text(
                when {
                    syncEnabled && !cloudStatus.signedIn -> "Conecta tu cuenta de TrackMaster en Ajustes para enviar el historial."
                    syncEnabled && sleepStatus.isNotBlank() -> sleepStatus
                    else -> "Comparte horarios, duración y origen del sueño con tu cuenta de TrackMaster."
                },
                style = MaterialTheme.typography.bodySmall,
            )
            Row {
                TextButton({ editing = true }) { Text("Corregir") }
                TextButton({ onNavigate("sleep_insights") }) { Text("Ver historial") }
                TextButton({ scope.launch { history.refresh() } }) { Text("Actualizar") }
            }
        }
    }
    if (editing) {
        val day = LocalDate.now()
        var start by remember { mutableStateOf(estimate?.let { formatter.format(java.time.Instant.ofEpochMilli(it.lastScreenOff)) } ?: "") }
        var end by remember { mutableStateOf(estimate?.let { formatter.format(java.time.Instant.ofEpochMilli(it.firstUnlock)) } ?: "") }
        var error by remember { mutableStateOf(false) }
        AlertDialog(onDismissRequest = { editing = false }, title = { Text("Corregir sueño de hoy") }, text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Ingresa las horas en formato 24 h. Si el inicio es posterior al final, se considera del día anterior.")
                OutlinedTextField(start, { start = it; error = false }, label = { Text("Inicio HH:mm") }, singleLine = true)
                OutlinedTextField(end, { end = it; error = false }, label = { Text("Despertar HH:mm") }, singleLine = true)
                if (error) Text("Horario inválido, futuro o mayor de 16 horas.", color = MaterialTheme.colorScheme.error)
            }
        }, confirmButton = { TextButton({
            val times = runCatching {
                val a = java.time.LocalTime.parse(start)
                val b = java.time.LocalTime.parse(end)
                val zone = java.time.ZoneId.systemDefault()
                val startDay = if (a > b) day.minusDays(1) else day
                startDay.atTime(a).atZone(zone).toInstant().toEpochMilli() to day.atTime(b).atZone(zone).toInstant().toEpochMilli()
            }.getOrNull()
            if (times == null) error = true else scope.launch {
                if (history.recordManual(day, times.first, times.second)) editing = false else error = true
            }
        }) { Text("Guardar") } }, dismissButton = { TextButton({ editing = false }) { Text("Cancelar") } })
    }
}

@Composable
private fun ModernDashboardContent(
    summary: DashboardSummary,
    pendingTasks: Int,
    pendingHabits: PendingHabitsUiState,
    yesterdayUnrecorded: Int,
    moneyBalance: String,
    sleepCard: @Composable () -> Unit,
    benefitsCard: @Composable () -> Unit,
    onNavigate: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val habitProgress = if (summary.habitsDueToday == 0) {
        0f
    } else {
        summary.habitsCompletedToday.toFloat() / summary.habitsDueToday.toFloat()
    }.coerceIn(0f, 1f)

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item {
            Surface(
                color = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                shape = MaterialTheme.shapes.large,
                tonalElevation = 2.dp,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(stringResource(R.string.tagline), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    LinearProgressIndicator(
                        progress = { habitProgress },
                        modifier = Modifier.fillMaxWidth().height(8.dp).clip(CircleShape),
                        color = MaterialTheme.colorScheme.primary,
                        trackColor = MaterialTheme.colorScheme.surfaceVariant,
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        MetricText("Habits", "${summary.habitsCompletedToday}/${summary.habitsDueToday}")
                        MetricText("Tasks", pendingTasks.toString())
                        MetricText("Focus", summary.focusScoreWeek.toString())
                    }
                }
            }
        }
        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                CompactStatCard(stringResource(R.string.money_balance_title), moneyBalance, Modifier.weight(1f))
                CompactStatCard("Journal", stringResource(R.string.journal_streak, summary.journalStreak), Modifier.weight(1f))
            }
        }
        item { Text(stringResource(com.trackermaster.core.ui.R.string.p8_today), style = MaterialTheme.typography.titleMedium) }
        item { benefitsCard() }
        item { sleepCard() }
        item { TrackerCard("Biblioteca", "Leer EPUB y PDF", onClick = { onNavigate("reading") }) }
        item { TrackerCard("Contexto digital", "Uso de apps, agenda y voz", onClick = { onNavigate("digital_context") }) }
        item { TrackerCard(title = stringResource(R.string.yesterday_review_title), subtitle = androidx.compose.ui.res.pluralStringResource(R.plurals.yesterday_review_count, yesterdayUnrecorded, yesterdayUnrecorded), onClick = { onNavigate("unrecorded") }) }
        item { PendingHabitsCard(pendingHabits,{ id -> onNavigate("${Routes.Habits.route}?habitId=$id") }) }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                ModernNavCard(Icons.Default.CheckCircle, stringResource(R.string.tracker_habits), "${summary.habitsCompletedToday}/${summary.habitsDueToday} · ${habitTimeLabel(summary)}", Color(0xFF2E7D32)) {
                    onNavigate(Routes.Habits.route)
                }
                ModernNavCard(Icons.Default.Payments, stringResource(R.string.tracker_expense), moneyBalance, Color(0xFF00695C)) {
                    onNavigate(Routes.Expense.route)
                }
                ModernNavCard(Icons.Default.Psychology, stringResource(R.string.tracker_focus), stringResource(R.string.focus_score, summary.focusScoreWeek), Color(0xFF5E35B1)) {
                    onNavigate(Routes.Focus.route)
                }
                ModernNavCard(Icons.Default.EditNote, stringResource(R.string.tracker_journal), stringResource(R.string.journal_streak, summary.journalStreak), Color(0xFFEF6C00)) {
                    onNavigate(Routes.Journal.route)
                }
            }
        }
    }
}

@Composable
private fun MetricText(label: String, value: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(value, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        Text(label, style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
internal fun CompactStatCard(title: String, value: String, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier.heightIn(min = 88.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        shape = MaterialTheme.shapes.medium,
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.SpaceBetween) {
            Text(title, style = MaterialTheme.typography.labelMedium)
            Text(value, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
private fun ModernNavCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    accent: Color,
    onClick: () -> Unit,
) {
    Card(
        onClick = onClick,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(14.dp).fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Surface(shape = CircleShape, color = accent.copy(alpha = 0.16f), contentColor = accent) {
                Icon(icon, contentDescription = null, modifier = Modifier.padding(10.dp).size(22.dp))
            }
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@androidx.compose.runtime.Composable
private fun habitTimeLabel(summary: com.trackermaster.core.domain.model.DashboardSummary): String =
    androidx.compose.ui.res.stringResource(com.trackermaster.core.ui.R.string.habit_time_summary,
        com.trackermaster.core.domain.habits.formatHabitMinutes(summary.habitTime.plannedMs),
        com.trackermaster.core.domain.habits.formatHabitMinutes(summary.habitTime.remainingMs))
