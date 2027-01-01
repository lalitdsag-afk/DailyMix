package com.dailymix.workout

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.ActiveCaloriesBurnedRecord
import androidx.health.connect.client.records.ExerciseSessionRecord
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.records.TotalCaloriesBurnedRecord
import androidx.health.connect.client.records.metadata.Device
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
 * Wraps AndroidX Health Connect 1.1.0 for two-way Samsung Health / Galaxy Watch 9 sync,
 * including real HeartRateRecord series & calorie burn received from the Wear OS app.
 */
class HealthConnectManager(private val context: Context) {

    val requiredPermissions: Set<String> = setOf(
        HealthPermission.getWritePermission(ExerciseSessionRecord::class),
        HealthPermission.getReadPermission(ExerciseSessionRecord::class),
        HealthPermission.getWritePermission(TotalCaloriesBurnedRecord::class),
        HealthPermission.getReadPermission(TotalCaloriesBurnedRecord::class),
        HealthPermission.getReadPermission(ActiveCaloriesBurnedRecord::class),
        HealthPermission.getWritePermission(HeartRateRecord::class),
        HealthPermission.getReadPermission(HeartRateRecord::class),
        HealthPermission.getReadPermission(StepsRecord::class)
    )

    fun getSdkStatus(): Int = HealthConnectClient.getSdkStatus(context, HEALTH_CONNECT_PACKAGE)

    fun isAvailable(): Boolean = getSdkStatus() == HealthConnectClient.SDK_AVAILABLE

    fun getClientOrNull(): HealthConnectClient? =
        if (isAvailable()) HealthConnectClient.getOrCreate(context) else null

    fun openHealthConnectStoreOrSettings() {
        val status = getSdkStatus()
        if (status == HealthConnectClient.SDK_UNAVAILABLE_PROVIDER_UPDATE_REQUIRED) {
            runCatching {
                context.startActivity(
                    Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$HEALTH_CONNECT_PACKAGE"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
        } else {
            runCatching {
                context.startActivity(
                    Intent("android.health.connect.action.HEALTH_HOME_SETTINGS")
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
        }
    }

    suspend fun hasAllPermissions(): Boolean {
        val client = getClientOrNull() ?: return false
        return client.permissionController.getGrantedPermissions().containsAll(requiredPermissions)
    }

    /**
     * Writes a finished workout (with optional real Galaxy Watch 9 heart rate samples)
     * into Health Connect so Samsung Health imports the full session, calories & HR curve!
     */
    suspend fun writeWorkout(
        title: String,
        startEpochMs: Long,
        endEpochMs: Long,
        estimatedKcal: Double,
        clientRecordId: String? = null,
        hrSamples: List<Pair<Long, Long>> = emptyList(),
        fromWatch: Boolean = false
    ): Boolean {
        val client = getClientOrNull() ?: return false
        if (!hasAllPermissions()) return false

        val startInstant = Instant.ofEpochMilli(startEpochMs)
        val endInstant = Instant.ofEpochMilli(maxOf(endEpochMs, startEpochMs + 60_000L))
        val startOffset = ZoneOffset.systemDefault().rules.getOffset(startInstant)
        val endOffset = ZoneOffset.systemDefault().rules.getOffset(endInstant)

        val watchDevice = Device(type = Device.TYPE_WATCH, manufacturer = "Samsung", model = "Galaxy Watch")
        val makeMeta: (String) -> Metadata = { suffix ->
            val recId = clientRecordId?.let { "dailymix-$it-$suffix" }
            when {
                fromWatch && recId != null -> Metadata.activelyRecorded(clientRecordId = recId, device = watchDevice)
                fromWatch -> Metadata.activelyRecorded(device = watchDevice)
                recId != null -> Metadata.manualEntry(clientRecordId = recId)
                else -> Metadata.manualEntry()
            }
        }

        val records = mutableListOf<Record>()
        records += ExerciseSessionRecord(
            metadata = makeMeta("session"),
            startTime = startInstant,
            startZoneOffset = startOffset,
            endTime = endInstant,
            endZoneOffset = endOffset,
            exerciseType = ExerciseSessionRecord.EXERCISE_TYPE_CALISTHENICS,
            title = title,
            notes = if (fromWatch) "Recorded live with Galaxy Watch sensors via Lalit's Fitness." else "No-equipment workout recorded by Lalit's Fitness."
        )

        if (estimatedKcal > 0.0) {
            records += TotalCaloriesBurnedRecord(
                metadata = makeMeta("kcal"),
                startTime = startInstant,
                startZoneOffset = startOffset,
                endTime = endInstant,
                endZoneOffset = endOffset,
                energy = Energy.kilocalories(estimatedKcal)
            )
        }

        if (hrSamples.isNotEmpty()) {
            val validSamples = hrSamples
                .filter { (_, bpm) -> bpm in 35..230 }
                .sortedBy { it.first }
                .map { (ts, bpm) ->
                    val clampedTs = ts.coerceIn(startEpochMs, maxOf(endEpochMs, startEpochMs + 60_000L))
                    HeartRateRecord.Sample(time = Instant.ofEpochMilli(clampedTs), beatsPerMinute = bpm)
                }
            if (validSamples.isNotEmpty()) {
                records += HeartRateRecord(
                    metadata = makeMeta("hr"),
                    startTime = startInstant,
                    startZoneOffset = startOffset,
                    endTime = endInstant,
                    endZoneOffset = endOffset,
                    samples = validSamples
                )
            }
        }

        client.insertRecords(records)
        return true
    }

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
            client.aggregate(AggregateRequest(setOf(StepsRecord.COUNT_TOTAL), range))[StepsRecord.COUNT_TOTAL]
        }.getOrNull()

        val activeKcal = runCatching {
            client.aggregate(
                AggregateRequest(setOf(ActiveCaloriesBurnedRecord.ACTIVE_CALORIES_TOTAL), range)
            )[ActiveCaloriesBurnedRecord.ACTIVE_CALORIES_TOTAL]?.inKilocalories
        }.getOrNull()

        val avgHr = runCatching {
            val resp = client.readRecords(ReadRecordsRequest(HeartRateRecord::class, range))
            val all = resp.records.flatMap { it.samples }
            if (all.isNotEmpty()) all.map { it.beatsPerMinute }.average() else null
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
