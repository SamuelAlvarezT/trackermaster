package com.trackermaster.app.digitalcontext

import android.content.pm.PackageManager
import android.health.connect.AggregateRecordsRequest
import android.health.connect.AggregateRecordsResponse
import android.health.connect.HealthConnectException
import android.health.connect.HealthConnectManager
import android.health.connect.TimeInstantRangeFilter
import android.health.connect.datatypes.AggregationType
import android.health.connect.datatypes.ExerciseSessionRecord
import android.health.connect.datatypes.SleepSessionRecord
import android.health.connect.datatypes.StepsRecord
import android.os.Build
import android.os.Bundle
import android.os.OutcomeReceiver
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import com.trackermaster.core.data.insights.HealthSleepImporter
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

private const val stepsPermission = "android.permission.health.READ_STEPS"
private const val sleepPermission = HealthSleepImporter.READ_SLEEP
private const val exercisePermission = "android.permission.health.READ_EXERCISE"
private val permissions = listOf(stepsPermission, sleepPermission, exercisePermission)

class HealthPrivacyActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                Text(
                    "TrackMaster muestra tus pasos, sueño y ejercicio en el Centro de Contexto Digital. " +
                        "Las sesiones importadas aparecen en el historial de sueño. Si activas el envío a TrackMaster PC, " +
                        "se sincronizan sus horarios, duración y origen con tu cuenta. Puedes revocar cada permiso desde Health Connect.",
                    Modifier.padding(32.dp),
                )
            }
        }
    }
}

@Composable
internal fun HealthContextCard(generation: Int) {
    ContextCard("Health Connect") {
        if (Build.VERSION.SDK_INT >= 34) HealthReadings(generation)
        else Text("Esta integración requiere Health Connect integrado en Android 14 o posterior.")
    }
}

@RequiresApi(34)
@Composable
private fun HealthReadings(generation: Int, vm: HealthSleepViewModel = hiltViewModel()) {
    val context = LocalContext.current
    val manager = remember(context) { context.getSystemService(HealthConnectManager::class.java) }
    if (manager == null) {
        Text("Health Connect no está disponible en este dispositivo.")
        return
    }
    var permissionRevision by remember { mutableIntStateOf(0) }
    var granted by remember { mutableStateOf(emptyList<String>()) }
    var readings by remember { mutableStateOf<List<String>?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { permissionRevision++ }

    LaunchedEffect(generation, permissionRevision) {
        granted = permissions.filter { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
        readings = null
        val now = Instant.now()
        val dayStart = LocalDate.now().atStartOfDay(ZoneId.systemDefault()).toInstant()
        val day = TimeInstantRangeFilter.Builder().setStartTime(dayStart).setEndTime(now).build()
        val lastDay = TimeInstantRangeFilter.Builder().setStartTime(now.minusSeconds(86400)).setEndTime(now).build()
        readings = buildList {
            if (stepsPermission in granted) add(readHealth("Pasos hoy") {
                manager.total(day, StepsRecord.STEPS_COUNT_TOTAL)?.toString()
            })
            if (sleepPermission in granted) add(readHealth("Sueño registrado en las últimas 24 h") {
                manager.total(lastDay, SleepSessionRecord.SLEEP_DURATION_TOTAL)?.let { "${it / 60_000} min" }
            })
            if (sleepPermission in granted) add(readHealth("Historial de TrackMaster") {
                vm.importer.refresh()?.let { "$it sesiones disponibles en Health Connect durante los últimos 30 días" }
            })
            if (exercisePermission in granted) add(readHealth("Ejercicio registrado hoy") {
                manager.total(day, ExerciseSessionRecord.EXERCISE_DURATION_TOTAL)?.let { "${it / 60_000} min" }
            })
        }
    }
    if (granted.size < permissions.size) {
        Button(onClick = { launcher.launch(permissions.filterNot(granted::contains).toTypedArray()) }) {
            Text("Permitir lectura en Health Connect")
        }
    }
    readings?.forEach { Text(it) }
}

@HiltViewModel
internal class HealthSleepViewModel @Inject constructor(val importer: HealthSleepImporter) : ViewModel()

private suspend fun readHealth(label: String, value: suspend () -> String?): String = try {
    "$label · ${value() ?: "Sin registros"}"
} catch (_: TimeoutCancellationException) {
    "$label · Health Connect no respondió"
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (_: RuntimeException) {
    "$label · No disponible"
}

@RequiresApi(34)
private suspend fun HealthConnectManager.total(time: TimeInstantRangeFilter, type: AggregationType<Long>): Long? =
    suspendCancellableCoroutine { result ->
        val request = AggregateRecordsRequest.Builder<Long>(time).addAggregationType(type).build()
        aggregate(request, { it.run() }, object : OutcomeReceiver<AggregateRecordsResponse<Long>, HealthConnectException> {
            override fun onResult(response: AggregateRecordsResponse<Long>) = result.resume(response.get(type))
            override fun onError(error: HealthConnectException) = result.resumeWithException(error)
        })
    }
