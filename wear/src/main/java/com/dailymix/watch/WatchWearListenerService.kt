package com.dailymix.watch

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.WearableListenerService

/**
 * Receives workout start and live pause/resume/next/prev/stop commands from the DailyMix phone app
 * via Wearable Data Layer and wakes/updates the Galaxy Watch 9 workout screen immediately.
 */
class WatchWearListenerService : WearableListenerService() {

    override fun onMessageReceived(event: MessageEvent) {
        val path = event.path
        val payload = String(event.data, Charsets.UTF_8)

        when (path) {
            PATH_START_ON_WATCH -> {
                // Deliver to active MainActivity if already open, AND launch/wake it if closed
                val openIntent = Intent(this, MainActivity::class.java).apply {
                    addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_SINGLE_TOP or
                            Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                    )
                    putExtra(EXTRA_START_PAYLOAD, payload)
                }
                runCatching { startActivity(openIntent) }
                // Also post a high-priority full-screen fallback notification in case Wear OS
                // suppresses background Activity launch while the screen is asleep
                postWakeNotification(openIntent)
                WatchEventBus.dispatch(EVENT_START, payload)
            }

            PATH_CONTROL -> {
                WatchEventBus.dispatch(EVENT_CONTROL, payload)
            }
        }
    }

    private fun postWakeNotification(openIntent: Intent) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                CHANNEL_ID,
                "Synced Workouts",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Wakes Lalit's Fitness Watch when you start a workout on your phone."
                setShowBadge(false)
            }
            nm.createNotificationChannel(ch)
        }
        val pi = PendingIntent.getActivity(
            this, 42, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val n = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle("Lalit's Fitness Started")
            .setContentText("Tap to track live HR & calories")
            .setCategory(Notification.CATEGORY_WORKOUT)
            .setAutoCancel(true)
            .setContentIntent(pi)
            .setFullScreenIntent(pi, true)
            .build()
        runCatching { nm.notify(NOTIF_ID, n) }
    }

    companion object {
        const val PATH_START_ON_WATCH = "/dailymix/start_on_watch"
        const val PATH_START_ON_PHONE = "/dailymix/start_on_phone"
        const val PATH_CONTROL = "/dailymix/control"
        const val PATH_HEALTH_LIVE = "/dailymix/health_live"
        const val PATH_WORKOUT_SUMMARY = "/dailymix/workout_summary"
        const val EXTRA_START_PAYLOAD = "extra_start_payload"
        const val EVENT_START = "start"
        const val EVENT_CONTROL = "control"
        private const val CHANNEL_ID = "dailymix_watch_sync"
        private const val NOTIF_ID = 501
    }
}

/**
 * Lightweight in-process event dispatcher connecting WatchWearListenerService to MainActivity.
 */
object WatchEventBus {
    @Volatile
    var listener: ((event: String, payload: String) -> Unit)? = null

    fun dispatch(event: String, payload: String) {
        listener?.invoke(event, payload)
    }
}
