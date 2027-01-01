package com.dailymix.workout

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import com.google.android.gms.wearable.DataEvent
import com.google.android.gms.wearable.DataEventBuffer
import com.google.android.gms.wearable.DataMapItem
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.WearableListenerService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * Receives real-time messages and persistent workout summaries from DailyMix Watch (Galaxy Watch 9).
 * - Starting on Watch wakes/opens Phone MainActivity with the animated male coach + voice guide
 * - Controls (Pause/Resume/Prev/Next/Stop) & live HR/calories stream directly into the active phone workout
 * - Completed watch summaries automatically sync into Health Connect -> Samsung Health even if phone app is closed
 */
class PhoneWearListenerService : WearableListenerService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onMessageReceived(event: MessageEvent) {
        val payload = String(event.data, Charsets.UTF_8)
        when (event.path) {
            PATH_START_ON_PHONE -> {
                val openIntent = Intent(this, MainActivity::class.java).apply {
                    addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_SINGLE_TOP or
                            Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                    )
                    putExtra(EXTRA_REMOTE_START, payload)
                }
                runCatching { startActivity(openIntent) }
                postStartNotification(openIntent, payload)
                PhoneEventBus.dispatch(EVENT_REMOTE_START, payload)
            }

            PATH_CONTROL -> PhoneEventBus.dispatch(EVENT_CONTROL, payload)
            PATH_HEALTH_LIVE -> PhoneEventBus.dispatch(EVENT_HEALTH_LIVE, payload)
            PATH_WORKOUT_SUMMARY -> {
                handleWorkoutSummary(payload)
                PhoneEventBus.dispatch(EVENT_SUMMARY, payload)
            }
        }
    }

    override fun onDataChanged(dataEvents: DataEventBuffer) {
        for (event in dataEvents) {
            if (event.type != DataEvent.TYPE_CHANGED) continue
            val uriPath = event.dataItem.uri.path ?: continue
            if (uriPath.startsWith("/dailymix/summary/")) {
                val map = DataMapItem.fromDataItem(event.dataItem).dataMap
                val payload = map.getString("payload") ?: continue
                handleWorkoutSummary(payload)
                PhoneEventBus.dispatch(EVENT_SUMMARY, payload)
            }
        }
    }

    private fun handleWorkoutSummary(payload: String) {
        scope.launch {
            runCatching {
                val obj = JSONObject(payload)
                val id = obj.optString("id", System.currentTimeMillis().toString())
                val focus = obj.optString("focus", "Full Body")
                val startMs = obj.optLong("startEpochMs", System.currentTimeMillis() - 60_000L)
                val endMs = obj.optLong("endEpochMs", System.currentTimeMillis())
                val calories = obj.optDouble("calories", 0.0)
                val hrArr = obj.optJSONArray("hrSamples")
                val samples = mutableListOf<Pair<Long, Long>>()
                if (hrArr != null) {
                    for (i in 0 until hrArr.length()) {
                        val pt = hrArr.optJSONArray(i) ?: continue
                        if (pt.length() >= 2) {
                            samples += pt.getLong(0) to pt.getLong(1)
                        }
                    }
                }
                HealthConnectManager(applicationContext).writeWorkout(
                    title = "Lalit's Fitness $focus Workout",
                    startEpochMs = startMs,
                    endEpochMs = endMs,
                    estimatedKcal = calories,
                    clientRecordId = id,
                    hrSamples = samples,
                    fromWatch = true
                )
            }
        }
    }

    private fun postStartNotification(openIntent: Intent, payload: String) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                CHANNEL_ID, "Watch Sync Alerts", NotificationManager.IMPORTANCE_HIGH
            ).apply { setShowBadge(false) }
            nm.createNotificationChannel(ch)
        }
        val focus = runCatching { JSONObject(payload).optString("focus", "Workout") }.getOrDefault("Workout")
        val pi = PendingIntent.getActivity(
            this, 77, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val n = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle("Workout Started on Watch")
            .setContentText("Tap to open $focus coach with voice & animations")
            .setCategory(Notification.CATEGORY_WORKOUT)
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()
        runCatching { nm.notify(NOTIF_ID, n) }
    }

    companion object {
        const val PATH_START_ON_WATCH = "/dailymix/start_on_watch"
        const val PATH_START_ON_PHONE = "/dailymix/start_on_phone"
        const val PATH_CONTROL = "/dailymix/control"
        const val PATH_HEALTH_LIVE = "/dailymix/health_live"
        const val PATH_WORKOUT_SUMMARY = "/dailymix/workout_summary"
        const val EXTRA_REMOTE_START = "extra_remote_start"
        const val EVENT_REMOTE_START = "remote_start"
        const val EVENT_CONTROL = "control"
        const val EVENT_HEALTH_LIVE = "health_live"
        const val EVENT_SUMMARY = "summary"
        private const val CHANNEL_ID = "dailymix_watch_phone_sync"
        private const val NOTIF_ID = 601
    }
}

object PhoneEventBus {
    @Volatile
    var listener: ((event: String, payload: String) -> Unit)? = null

    fun dispatch(event: String, payload: String) {
        listener?.invoke(event, payload)
    }
}
