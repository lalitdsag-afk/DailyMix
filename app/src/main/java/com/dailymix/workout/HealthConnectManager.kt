package com.dailymix.workout

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.ActiveCaloriesBurnedRecord
import androidx.health.connect.client.records.ExerciseSessionRecord
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.records.TotalCaloriesBurnedRecord
import androidx.health.connect.client.records.metadata.Metadata
import androidx.health.connect.client.request.AggregateRequest
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import androidx.health.connect.client.units.Energy
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

data class DailyHealthSummary(
    val statusMessage: String,
    val connected: Boolean,
    val steps: Long? = null,
    val avgHr: Double? = null,
    val calories: Double? = null
)

/**
 * Wraps AndroidX Health Connect 1.1.0 for two-way Samsung Health / Galaxy Watch 9 sync.
 */
class HealthConnectManager(private val context: Context) {

    val requiredPermissions: Set<String> = setOf(
        HealthPermission.getWritePermission(ExerciseSessionRecord::class),
        HealthPermission.getReadPermission(ExerciseSessionRecord::class),
        HealthPermission.getWritePermission(TotalCaloriesBurnedRecord::class),
        HealthPermission.getReadPermission(TotalCaloriesBurnedRecord::class),
        HealthPermission.getReadPermission(ActiveCaloriesBurnedRecord::class),
        HealthPermission.getReadPermission(HeartRateRecord::class),
        HealthPermission.getReadPermission(StepsRecord::class)
    )

    fun getSdkStatus(): Int {
        return HealthConnectClient.getSdkStatus(context, HEALTH_CONNECT_PACKAGE)
    }

    fun isAvailable(): Boolean {
        return getSdkStatus() == HealthConnectClient.SDK_AVAILABLE
    }

    fun getClientOrNull(): HealthConnectClient? {
        return if (isAvailable()) HealthConnectClient.getOrCreate(context) else null
    }

    fun openHealthConnectStoreOrSettings() {
        val status = getSdkStatus()
        if (status == HealthConnectClient.SDK_UNAVAILABLE_PROVIDER_UPDATE_REQUIRED) {
            val intent = Intent(Intent.ACTION_VIEW).apply {
                data = Uri.parse("market://details?id=$HEALTH_CONNECT_PACKAGE")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            runCatching { context.startActivity(intent) }
        } else {
            val intent = Intent("android.health.connect.action.HEALTH_HOME_SETTINGS").apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            runCatching { context.startActivity(intent) }
        }
    }

    suspend fun hasAllPermissions(): Boolean {
        val client = getClientOrNull() ?: return false
        val granted = client.permissionController.getGrantedPermissions()
        return granted.containsAll(requiredPermissions)
    }

    /**
     * Writes a finished DailyMix no-equipment workout to Health Connect.
     * Samsung Health imports this automatically once enabled in:
     *   Samsung Health -> Settings -> Health Connect
     */
    suspend fun writeWorkout(
        title: String,
        startEpochMs: Long,
        endEpochMs: Long,
        estimatedKcal: Double
    ): Boolean {
        val client = getClientOrNull() ?: return false
        if (!hasAllPermissions()) return false

        val startInstant = Instant.ofEpochMilli(startEpochMs)
        val endInstant = Instant.ofEpochMilli(maxOf(endEpochMs, startEpochMs + 60_000L))
        val offset = ZoneOffset.systemDefault().rules.getOffset(startInstant)
        val endOffset = ZoneOffset.systemDefault().rules.getOffset(endInstant)

        val records = mutableListOf<androidx.health.connect.client.records.Record>()
        records += ExerciseSessionRecord(
            metadata = Metadata.manualEntry(),
            startTime = startInstant,
            startZoneOffset = offset,
            endTime = endInstant,
            endZoneOffset = endOffset,
            exerciseType = ExerciseSessionRecord.EXERCISE_TYPE_CALISTHENICS,
            title = title,
            notes = "No-equipment daily mixed workout recorded by DailyMix."
        )
        if (estimatedKcal > 0.0) {
            records += TotalCaloriesBurnedRecord(
                metadata = Metadata.manualEntry(),
                startTime = startInstant,
                startZoneOffset = offset,
                endTime = endInstant,
                endZoneOffset = endOffset,
                energy = Energy.kilocalories(estimatedKcal)
            )
        }
        client.insertRecords(records)
        return true
    }

    /**
     * Reads today's Steps, average Heart Rate (bpm), and Active Calories
     * synced from Galaxy Watch 9 -> Samsung Health -> Health Connect.
     */
    suspend fun readTodaySummary(): DailyHealthSummary {
        val client = getClientOrNull() ?: return DailyHealthSummary(
            statusMessage = "Install or enable Health Connect on this device to sync with Samsung Health.",
            connected = false
        )
        if (!hasAllPermissions()) {
            return DailyHealthSummary(
                statusMessage = "Tap Connect to grant Health Connect permissions (then enable Samsung Health → Settings → Health Connect).",
                connected = false
            )
        }

        val zone = ZoneId.systemDefault()
        val startOfDay = LocalDate.now(zone).atStartOfDay(zone).toInstant()
        val now = Instant.now()
        val range = TimeRangeFilter.between(startOfDay, now)

        val stepsTotal = runCatching {
            client.aggregate(
                AggregateRequest(metrics = setOf(StepsRecord.COUNT_TOTAL), timeRangeFilter = range)
            )[StepsRecord.COUNT_TOTAL]
        }.getOrNull()

        val activeKcal = runCatching {
            client.aggregate(
                AggregateRequest(
                    metrics = setOf(ActiveCaloriesBurnedRecord.ACTIVE_CALORIES_TOTAL),
                    timeRangeFilter = range
                )
            )[ActiveCaloriesBurnedRecord.ACTIVE_CALORIES_TOTAL]?.inKilocalories
        }.getOrNull()

        val avgHr = runCatching {
            val hrResp = client.readRecords(
                ReadRecordsRequest(recordType = HeartRateRecord::class, timeRangeFilter = range)
            )
            val samples = hrResp.records.flatMap { it.samples }
            if (samples.isNotEmpty()) samples.map { it.beatsPerMinute }.average() else null
        }.getOrNull()

        return DailyHealthSummary(
            statusMessage = "Connected to Health Connect · Two-way Samsung Health sync active.",
            connected = true,
            steps = stepsTotal,
            avgHr = avgHr,
            calories = activeKcal
        )
    }

    companion object {
        const val HEALTH_CONNECT_PACKAGE = "com.google.android.apps.healthdata"
    }
}
