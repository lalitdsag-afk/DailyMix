package com.dailymix.watch

import android.content.Context
import androidx.concurrent.futures.await
import androidx.health.services.client.ExerciseUpdateCallback
import androidx.health.services.client.HealthServices
import androidx.health.services.client.data.Availability
import androidx.health.services.client.data.DataType
import androidx.health.services.client.data.ExerciseConfig
import androidx.health.services.client.data.ExerciseLapSummary
import androidx.health.services.client.data.ExerciseType
import androidx.health.services.client.data.ExerciseUpdate
import kotlin.math.max

data class WatchHealthSnapshot(
    val currentBpm: Int = 0,
    val avgBpm: Int = 0,
    val maxBpm: Int = 0,
    val calories: Double = 0.0,
    val source: String = "Est.", // "Watch", "HR Formula", or "Est."
    val sensorActive: Boolean = false
)

/**
 * Standalone Galaxy Watch 9 sensor & calorie engine powered by Wear OS Health Services 1.1.0.
 * Zero phone connection required.
 *
 * Calorie priority:
 *   1. Real hardware-computed DataType.CALORIES_TOTAL from Health Services ("Watch")
 *   2. Keytel heart-rate expenditure formula from live HR sensor ("HR Formula")
 *   3. Calibrated exercise kcalPerMin rate if sensors are denied ("Est.")
 */
class WatchHealthEngine(
    context: Context,
    private val onUpdate: (WatchHealthSnapshot) -> Unit
) {
    private val exerciseClient = runCatching {
        HealthServices.getClient(context).exerciseClient
    }.getOrNull()

    private var weightKg: Double = 70.0
    private var ageYears: Int = 30

    private var running = false
    private var currentBpm = 0
    private var bpmSum = 0.0
    private var bpmCount = 0
    private var maxBpm = 0

    private var hardwareCalories: Double? = null
    private var computedCalories = 0.0
    private var sensorActive = false
    private val hrSamples = mutableListOf<Pair<Long, Long>>() // (epochMs, bpm)
    private var lastSampleMs = 0L

    private val callback = object : ExerciseUpdateCallback {
        override fun onExerciseUpdateReceived(update: ExerciseUpdate) {
            val metrics = update.latestMetrics

            val hrPoints = metrics.getData(DataType.HEART_RATE_BPM)
            if (hrPoints.isNotEmpty()) {
                val latest = hrPoints.last().value
                if (latest > 30.0 && latest < 240.0) {
                    currentBpm = latest.toInt()
                    bpmSum += latest
                    bpmCount++
                    if (currentBpm > maxBpm) maxBpm = currentBpm
                    val now = System.currentTimeMillis()
                    if (now - lastSampleMs >= 5000L && hrSamples.size < 720) {
                        hrSamples += now to currentBpm.toLong()
                        lastSampleMs = now
                    }
                    sensorActive = true
                }
            }

            val calPoint = metrics.getData(DataType.CALORIES_TOTAL)
            if (calPoint != null && calPoint.total > 0.0) {
                hardwareCalories = calPoint.total
                sensorActive = true
            }

            emitSnapshot()
        }

        override fun onLapSummaryReceived(lapSummary: ExerciseLapSummary) {}
        override fun onRegistered() {}
        override fun onRegistrationFailed(throwable: Throwable) {
            sensorActive = false
            emitSnapshot()
        }

        override fun onAvailabilityChanged(dataType: DataType<*, *>, availability: Availability) {}
    }

    fun getHrSamplesCopy(): List<Pair<Long, Long>> = synchronized(hrSamples) { hrSamples.toList() }

    fun setProfile(weightKg: Double, ageYears: Int) {
        this.weightKg = weightKg.coerceIn(35.0, 200.0)
        this.ageYears = ageYears.coerceIn(14, 95)
    }

    fun resetMetrics() {
        currentBpm = 0
        bpmSum = 0.0
        bpmCount = 0
        maxBpm = 0
        hardwareCalories = null
        computedCalories = 0.0
        sensorActive = false
        synchronized(hrSamples) { hrSamples.clear() }
        lastSampleMs = 0L
        emitSnapshot()
    }

    suspend fun startSession() {
        resetMetrics()
        running = true
        val client = exerciseClient ?: return

        runCatching {
            client.setUpdateCallback(callback)
            val caps = client.getCapabilitiesAsync().await()
            val chosenType = when {
                ExerciseType.CALISTHENICS in caps.supportedExerciseTypes -> ExerciseType.CALISTHENICS
                ExerciseType.WORKOUT in caps.supportedExerciseTypes -> ExerciseType.WORKOUT
                else -> caps.supportedExerciseTypes.firstOrNull() ?: ExerciseType.WORKOUT
            }

            val typeCaps = caps.getExerciseTypeCapabilities(chosenType)
            val desired = mutableSetOf<DataType<*, *>>()
            if (DataType.HEART_RATE_BPM in typeCaps.supportedDataTypes) {
                desired += DataType.HEART_RATE_BPM
            }
            if (DataType.CALORIES_TOTAL in typeCaps.supportedDataTypes) {
                desired += DataType.CALORIES_TOTAL
            }

            val config = ExerciseConfig.Builder(chosenType)
                .setDataTypes(desired)
                .setIsAutoPauseAndResumeEnabled(false)
                .setIsGpsEnabled(false)
                .build()

            client.startExerciseAsync(config).await()
            sensorActive = desired.isNotEmpty()
            emitSnapshot()
        }.onFailure {
            sensorActive = false
            emitSnapshot()
        }
    }

    suspend fun pauseSession() {
        running = false
        runCatching { exerciseClient?.pauseExerciseAsync()?.await() }
    }

    suspend fun resumeSession() {
        running = true
        runCatching { exerciseClient?.resumeExerciseAsync()?.await() }
    }

    suspend fun endSession(): WatchHealthSnapshot {
        running = false
        runCatching {
            exerciseClient?.endExerciseAsync()?.await()
            exerciseClient?.clearUpdateCallbackAsync(callback)?.await()
        }
        return currentSnapshot()
    }

    /**
     * Called once per active second from the workout timer.
     * Accumulates Keytel HR-based calories (or exercise MET fallback) when hardware CALORIES_TOTAL
     * isn't yet available so calorie burn always updates smoothly.
     */
    fun onSecondTick(exerciseKcalPerMin: Double, isRest: Boolean) {
        if (!running) return
        val kcalPerMin = if (currentBpm >= 55) {
            // Keytel heart-rate calorie burn estimate (gender-neutral average of M/F constants)
            val hrRate = ((-37.75 + 0.540 * currentBpm + 0.036 * weightKg + 0.138 * ageYears) / 4.184)
            max(1.2, hrRate)
        } else {
            exerciseKcalPerMin * (if (isRest) 0.4 else 1.0)
        }
        computedCalories += kcalPerMin / 60.0
        emitSnapshot()
    }

    fun currentSnapshot(): WatchHealthSnapshot {
        val avg = if (bpmCount > 0) (bpmSum / bpmCount).toInt() else 0
        val hw = hardwareCalories
        val (cal, src) = when {
            hw != null && hw > 0.2 -> hw to "Watch"
            currentBpm >= 55 || bpmCount > 0 -> computedCalories to "HR Formula"
            else -> computedCalories to "Est."
        }
        return WatchHealthSnapshot(
            currentBpm = currentBpm,
            avgBpm = avg,
            maxBpm = maxBpm,
            calories = cal,
            source = src,
            sensorActive = sensorActive
        )
    }

    private fun emitSnapshot() {
        onUpdate(currentSnapshot())
    }
}
