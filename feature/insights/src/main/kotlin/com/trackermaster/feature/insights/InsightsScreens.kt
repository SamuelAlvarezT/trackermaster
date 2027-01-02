package com.trackermaster.feature.insights

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.trackermaster.core.data.insights.*
import com.trackermaster.core.domain.insights.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import java.time.*
import kotlin.math.roundToInt
import javax.inject.Inject
import dagger.hilt.android.lifecycle.HiltViewModel

@HiltViewModel
class InsightsViewModel @Inject constructor(private val repo: LifeRepository,private val reviewsRepo: LifeReviews,private val apiKey: LifeApiKey,private val moneyPreferences: com.trackermaster.core.data.money.MoneyPreferencesRepository?=null,val speechClient: ReportSpeechClient=ReportSpeechClient(apiKey), sleepHistory: SleepHistory? = null): ViewModel() {
    val selection=MutableStateFlow(LifePeriod.LAST_SEVEN to LocalDate.now())
    val error=MutableStateFlow<String?>(null)
    val working=MutableStateFlow(false)
    val sleepSessions = sleepHistory?.sessions ?: MutableStateFlow(emptyMap<LocalDate, List<SleepEstimate>>())
    val hideMoney=(moneyPreferences?.preferences?.map { it.hideAmounts } ?: flowOf(false))
        .catch { emit(true) }.stateIn(viewModelScope,SharingStarted.WhileSubscribed(5000),true)
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val report=selection.flatMapLatest { repo.report(it.first,it.second) }.catch { error.value="No se pudo calcular el informe" }
        .stateIn(viewModelScope,SharingStarted.WhileSubscribed(5000),null)
    val goals=repo.goals().stateIn(viewModelScope,SharingStarted.WhileSubscribed(5000),emptyList())
    val goalProgress=repo.goalProgress().stateIn(viewModelScope,SharingStarted.WhileSubscribed(5000),emptyMap())
    val choices=repo.choices().stateIn(viewModelScope,SharingStarted.WhileSubscribed(5000),LifeChoices())
    val reviews=repo.reviews().stateIn(viewModelScope,SharingStarted.WhileSubscribed(5000),emptyList())
    fun save(goal: LifeGoal,onSaved: ()->Unit) = viewModelScope.launch { runCatching { repo.save(goal) }.onSuccess { onSaved() }.onFailure { error.value=it.message ?: "No se pudo guardar" } }
    fun delete(id: String) = viewModelScope.launch { runCatching { repo.delete(id) }.onFailure { error.value="No se pudo eliminar" } }
    fun generate(ai: Boolean=false,refresh: Boolean=false) = viewModelScope.launch {
        if(working.value) return@launch
        working.value=true
        try { reviewsRepo.generate(selection.value.first,selection.value.second,ai,refresh) }
        catch(e: Exception) { error.value=e.message ?: "No se pudo generar la revisión" }
        finally { working.value=false }
    }
    val geminiConfigured = apiKey.isConfigured
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InsightsScreen(initialTab: Int=0,initialFilter: String="Todas",onBack: ()->Unit={},vm: InsightsViewModel=hiltViewModel(),reviewId: String?=null,
    planningReview: @Composable () -> Unit = {}) {
    var tab by remember { mutableIntStateOf(initialTab) }
    val error by vm.error.collectAsStateWithLifecycle()
    Scaffold(contentWindowInsets=WindowInsets(0,0,0,0),topBar={ TopAppBar(title={ Text("Estadísticas",maxLines=1) },navigationIcon={ IconButton(onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack,"Volver") } }) }) { pad ->
        Column(Modifier.padding(pad)) {
            ScrollableTabRow(selectedTabIndex=tab,edgePadding=8.dp) {
                listOf("Resultados","Objetivos y planes","Revisiones").forEachIndexed { i,title -> Tab(selected=tab==i,onClick={tab=i},text={Text(title)}) }
            }
            when(tab) { 0 -> Results(vm,initialFilter);1 -> GoalsPanel(vm);else -> ReviewsPanel(vm,reviewId,planningReview) }
        }
    }
    error?.let { AlertDialog(onDismissRequest={vm.error.value=null},title={Text("Aviso")},text={Text(it)},confirmButton={TextButton({vm.error.value=null}) {Text("Cerrar")}}) }
}

@Composable
private fun PeriodSelector(vm: InsightsViewModel) {
    val selection by vm.selection.collectAsStateWithLifecycle()
    var menu by remember { mutableStateOf(false) }
    var date by remember { mutableStateOf(false) };var anchor by remember { mutableStateOf(selection.second.toString()) }
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
        Box {
            TextButton({menu=true}) { Text(selection.first.label+" ▾") }
            DropdownMenu(menu,{menu=false}) { LifePeriod.entries.forEach { period -> DropdownMenuItem(text={Text(period.label)},onClick={vm.selection.value=period to selection.second;menu=false}) } }
        }
        TextButton({anchor=selection.second.toString();date=true}) { Text(selection.second.toString()) }
    }
    if(date) AlertDialog(onDismissRequest={date=false},title={Text("Fecha del periodo")},text={OutlinedTextField(anchor,{anchor=it},label={Text("AAAA-MM-DD")})},
        confirmButton={TextButton({vm.selection.value=selection.first to LocalDate.parse(anchor);date=false},enabled=runCatching {LocalDate.parse(anchor)<=LocalDate.now()}.getOrDefault(false)) {Text("Consultar")}},dismissButton={TextButton({date=false}) {Text("Cancelar")}})
}

@Composable
private fun Results(vm: InsightsViewModel,initialFilter: String) {
    val report by vm.report.collectAsStateWithLifecycle()
    val sleepSessions by vm.sleepSessions.collectAsStateWithLifecycle()
    val hideMoney by vm.hideMoney.collectAsStateWithLifecycle()
    var filter by remember { mutableStateOf(initialFilter) }
    LazyColumn(contentPadding=PaddingValues(16.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
        item { PeriodSelector(vm) }
        report?.let { r ->
            item { Text("${r.comparison.current.start} — ${r.comparison.current.end}\nFrente a ${r.comparison.previous.start} — ${r.comparison.previous.end}\n${if(r.comparison.provisional) "Informe provisional" else "Periodo cerrado"}",style=MaterialTheme.typography.bodySmall) }
            item { ReportSpeechButton(vm.speechClient,ReportSpeechContract.live(r)) }
            item { LazyRow(horizontalArrangement=Arrangement.spacedBy(6.dp)) { items(listOf("Todas","Habits","Tasks","Money","Focus","Journal","Sueño","Lectura","Objetivos")) { name -> FilterChip(selected=filter==name,onClick={filter=name},label={Text(name)}) } } }
            if (filter == "Lectura" || (filter == "Todas" && r.readingDaily.isNotEmpty())) item {
                DailyChart("Lectura · minutos activos por día",r.comparison.current,r.readingDaily,"min")
            }
            if(filter in listOf("Todas","Habits")) item { DailyChart("Habits · evolución en días equivalentes",r.comparison.current,r.habitDaily,"días") }
            if(filter in listOf("Todas","Focus")) item { DailyChart("Focus · minutos por día",r.comparison.current,r.focusDaily,"min") }
            if(filter == "Sueño" || (filter == "Todas" && r.sleepDaily.isNotEmpty())) item {
                DailyChart("Sueño registrado por día",r.comparison.current,r.sleepDaily,"h")
            }
            if (filter == "Sueño") {
                val days = sleepSessions.filterKeys { it in r.comparison.current }.toSortedMap(reverseOrder())
                items(days.entries.toList(), key = { "sleep-${it.key}" }) { (day, sessions) ->
                    val zone = ZoneId.systemDefault()
                    val time = java.time.format.DateTimeFormatter.ofPattern("HH:mm").withZone(zone)
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(day.toString(), style = MaterialTheme.typography.titleSmall)
                            sessions.forEach { session ->
                                val start = time.format(Instant.ofEpochMilli(session.lastScreenOff))
                                val end = time.format(Instant.ofEpochMilli(session.firstUnlock))
                                val minutes = session.durationMillis / 60_000L
                                Text("$start – $end · ${minutes / 60} h ${minutes % 60} min")
                                Text(session.source.label, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            }
            items(r.metrics.filter { filter=="Todas" || it.title.startsWith(filter) },key={it.key}) { metric ->
                Card(Modifier.fillMaxWidth()) { Column(Modifier.padding(14.dp),verticalArrangement=Arrangement.spacedBy(5.dp)) {
                    Text(metric.title,style=MaterialTheme.typography.titleSmall)
                    if(hideMoney && metric.title.startsWith("Money")) {
                        Text("Importes ocultos. Cambia la visibilidad desde Money.",style=MaterialTheme.typography.bodySmall)
                    } else {
                    if (!metric.hasData) Text("Sin datos para calcular este indicador",style=MaterialTheme.typography.bodyMedium)
                    else {
                        Text(metricValue(metric.value,metric.unit) + if (metric.detail.isNotBlank() && metric.unit == "%") " · ${metric.detail}" else "",style=MaterialTheme.typography.headlineSmall)
                        if (metric.previousHasData) {
                            MetricBars(metric.value,metric.previous,metric.unit,metric.unit == "%" || metric.unit == "% de días")
                            Text("Anterior: ${metricValue(metric.previous,metric.unit)} · Variación relativa: ${LifeCalculations.variation(metric.value,metric.previous)}",style=MaterialTheme.typography.bodySmall)
                            if(metric.unit == "%" || metric.unit == "% de días") Text("Diferencia: ${if (metric.value >= metric.previous) "+" else ""}${formatInsightNumber(metric.value-metric.previous)} puntos porcentuales",style=MaterialTheme.typography.bodySmall)
                        } else Text("Periodo anterior: sin datos comparables",style=MaterialTheme.typography.bodySmall)
                    }
                    if(metric.detail.isNotBlank() && (!metric.hasData || metric.unit != "%")) Text(metric.detail,style=MaterialTheme.typography.bodySmall)
                    }
                } }
            }
            if(filter in listOf("Todas","Habits")) item { Text("Hábitos con mayor dificultad",style=MaterialTheme.typography.titleMedium)
                if(r.difficulties.isEmpty()) Text("Sin fechas programadas suficientes") else r.difficulties.forEach { Text("${it.first}: ${formatInsightNumber(it.second*100)} %") }
            }
            item { Text("Los indicadores sin base suficiente se muestran como sin datos. Las fechas de creación desconocidas y finalizaciones antiguas sin hora no se inventan.",style=MaterialTheme.typography.bodySmall) }
        } ?: item { CircularProgressIndicator() }
    }
}

internal fun metricValue(value: Double, unit: String): String =
    if (unit == "COP" || unit == "USD") com.trackermaster.core.domain.money.Money.fromLegacy(value,unit).format(java.util.Locale.US)
    else "${formatInsightNumber(value)} $unit"

internal fun formatInsightNumber(value: Double): String =
    java.text.DecimalFormat("#,##0.##", java.text.DecimalFormatSymbols(java.util.Locale.US)).format(value)

@Composable
private fun MetricBars(current: Double,previous: Double,unit: String,percentage: Boolean) {
    var selected by remember(current,previous,unit) { mutableStateOf<String?>(null) }
    val currentColor=MaterialTheme.colorScheme.secondary
    val previousColor=MaterialTheme.colorScheme.primary
    val min=if (percentage) 0.0 else minOf(0.0,current,previous)
    val max=if (percentage) 100.0 else maxOf(0.0,current,previous).coerceAtLeast(min+1.0)
    val range=(max-min).coerceAtLeast(1e-9)
    Column(verticalArrangement=Arrangement.spacedBy(4.dp)) {
        Text("Actual: ${metricValue(current,unit)}",style=MaterialTheme.typography.labelSmall)
        Canvas(Modifier.fillMaxWidth().height(24.dp).pointerInput(current,unit) { detectTapGestures { selected = "Actual: ${metricValue(current,unit)}" } }) {
            val zero=((-min/range)*size.width).toFloat()
            drawLine(currentColor,Offset(zero,size.height/2),Offset(((current-min)/range*size.width).toFloat(),size.height/2),strokeWidth=size.height/2)
        }
        Text("Anterior: ${metricValue(previous,unit)}",style=MaterialTheme.typography.labelSmall)
        Canvas(Modifier.fillMaxWidth().height(24.dp).pointerInput(previous,unit) { detectTapGestures { selected = "Anterior: ${metricValue(previous,unit)}" } }) {
            val zero=((-min/range)*size.width).toFloat()
            drawLine(previousColor,Offset(zero,size.height/2),Offset(((previous-min)/range*size.width).toFloat(),size.height/2),strokeWidth=size.height/2)
        }
        Text("Escala: ${metricValue(min,unit)} — ${metricValue(max,unit)}",style=MaterialTheme.typography.labelSmall)
        selected?.let { Text(it,style=MaterialTheme.typography.bodySmall) }
    }
}

@Composable
private fun DailyChart(title: String,span: DateSpan,values: Map<LocalDate,Double>, unit: String) {
    val color=MaterialTheme.colorScheme.secondary
    val axis=MaterialTheme.colorScheme.outline
    var selected by remember(span,values) { mutableStateOf<LocalDate?>(null) }
    Card(Modifier.fillMaxWidth()) { Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
        Text(title,style=MaterialTheme.typography.titleSmall)
        if(values.isEmpty()) Text("Sin datos en el periodo",Modifier.padding(vertical=16.dp))
        else {
            val min=minOf(0.0,values.values.minOrNull() ?: 0.0)
            val observedMax=maxOf(0.0,values.values.maxOrNull() ?: 0.0)
            val max=if (observedMax > min) observedMax else min + 1.0
            val count=span.days.toInt().coerceAtLeast(1)
            Text("Unidad: $unit", style = MaterialTheme.typography.labelSmall)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.widthIn(min = 36.dp, max = 96.dp).height(140.dp).padding(end = 6.dp, top = 4.dp, bottom = 4.dp), verticalArrangement = Arrangement.SpaceBetween) {
                Text(formatInsightNumber(max), style = MaterialTheme.typography.labelSmall, maxLines = 1)
                Text(formatInsightNumber((max + min) / 2), style = MaterialTheme.typography.labelSmall, maxLines = 1)
                Text(formatInsightNumber(min), style = MaterialTheme.typography.labelSmall, maxLines = 1)
            }
            Canvas(Modifier.weight(1f).height(140.dp).padding(4.dp).pointerInput(span,values) {
                detectTapGestures { point ->
                    val index=if(count==1) 0 else ((point.x/size.width)*(count-1)).roundToInt().coerceIn(0,count-1)
                    selected=span.start.plusDays(index.toLong())
                }
            }) {
                val range=max-min
                for (line in 0..4) {
                    val y = size.height * line / 4f
                    drawLine(axis.copy(alpha = 0.22f), Offset(0f, y), Offset(size.width, y), strokeWidth = 1.dp.toPx())
                }
                val zero=(size.height*(max/range)).toFloat()
                drawLine(axis,Offset(0f,zero),Offset(size.width,zero),strokeWidth=1.dp.toPx())
                var previous: Offset?=null
                for(index in 0 until count) {
                    val value=values[span.start.plusDays(index.toLong())]
                    if(value==null) { previous=null; continue }
                    val point=Offset(if(count==1) size.width/2 else size.width*index/(count-1),
                        (size.height*(max-value)/range).toFloat().coerceIn(0f,size.height))
                    previous?.let { drawLine(color,it,point,strokeWidth=2.dp.toPx()) }
                    drawCircle(color,radius=3.dp.toPx(),center=point)
                    previous=point
                }
            }
            }
            selected?.let { day -> Text("$day: ${values[day]?.let { "${formatInsightNumber(it)} $unit" } ?: "sin datos"}",style=MaterialTheme.typography.bodySmall) }
        }
        Text("${span.start} — ${span.end} · Toca la gráfica para consultar un día",style=MaterialTheme.typography.labelSmall)
    } }
}

@Composable
private fun ReviewsPanel(vm: InsightsViewModel, reviewId: String?, planningReview: @Composable () -> Unit) {
    val records by vm.reviews.collectAsStateWithLifecycle();val busy by vm.working.collectAsStateWithLifecycle()
    val hideMoney by vm.hideMoney.collectAsStateWithLifecycle()
    var selected by remember { mutableStateOf<ReviewRecord?>(null) }
    val geminiConfigured by vm.geminiConfigured.collectAsStateWithLifecycle()
    var opened by remember(reviewId) { mutableStateOf(false) }
    val context = androidx.compose.ui.platform.LocalContext.current
    var notificationsAllowed by remember {
        mutableStateOf(androidx.core.app.NotificationManagerCompat.from(context).areNotificationsEnabled())
    }
    val notificationPermission = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
    ) { granted -> notificationsAllowed = granted }
    LaunchedEffect(reviewId,records) {
        if (!opened && reviewId != null) records.firstOrNull { it.id == reviewId }?.let {
            selected = it
            opened = true
        }
    }
    LazyColumn(contentPadding=PaddingValues(16.dp),verticalArrangement=Arrangement.spacedBy(10.dp)) {
        item {
            PeriodSelector(vm)
            planningReview()
            Text("Gemini prepara la revisión de los últimos siete días el domingo o en la siguiente apertura.")
            if (!notificationsAllowed && android.os.Build.VERSION.SDK_INT >= 33) {
                TextButton({ notificationPermission.launch(android.Manifest.permission.POST_NOTIFICATIONS) }) { Text("Activar aviso semanal") }
            }
        }
        item { Button({vm.generate()},enabled=!busy) {Text("Guardar revisión local")} }
        if (geminiConfigured) {
            item { OutlinedButton({vm.generate(ai=true)},enabled=!busy) {Text("Analizar con Gemini")} }
            item { TextButton({vm.generate(ai=true,refresh=true)},enabled=!busy) {Text("Actualizar análisis")} }
        } else item { Text("Añade tu clave en Ajustes → Gemini para activar el análisis con IA.") }
        if (busy) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
        if(records.isEmpty()) item {Text("Aún no hay revisiones guardadas.")}
        items(records,key={it.id}) { record -> OutlinedCard(onClick={selected=record},modifier=Modifier.fillMaxWidth()) { Column(Modifier.padding(12.dp)) {
            Text("${LifePeriod.valueOf(record.period).label}: ${record.start} — ${record.end}")
            Text("${if(record.provisional) "Provisional" else "Periodo cerrado"} · ${Instant.ofEpochMilli(record.createdAt).atZone(ZoneId.systemDefault()).toLocalDateTime()}",style=MaterialTheme.typography.labelSmall)
            Text(if(record.analysis.startsWith("Interpretación de IA")) "Interpretación de IA guardada" else "Revisión local")
        } } }
    }
    selected?.let { r -> AlertDialog(onDismissRequest={selected=null},title={Text("Revisión ${r.start}")},text={LazyColumn(verticalArrangement=Arrangement.spacedBy(12.dp)) {
        item {ReportSpeechButton(vm.speechClient, ReportSpeechContract.saved(r.calculated,r.provisional))}
        item {ReviewMarkdown(if(hideMoney) r.calculated.lineSequence().filterNot {it.startsWith("Money")}.joinToString("\n") else r.calculated)}
        item {if(hideMoney) Text("Análisis guardado. Para consultarlo completo, muestra los importes desde Money.") else ReviewMarkdown(r.analysis)}
    }},confirmButton={TextButton({selected=null}) {Text("Cerrar")}}) }
}
