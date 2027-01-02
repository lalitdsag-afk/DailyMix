package com.dailymix.workout

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.media.AudioAttributes
import android.os.Build
import android.os.Bundle
import android.os.VibrationEffect
import android.os.Vibrator
import android.provider.CalendarContract
import android.speech.tts.TextToSpeech
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.health.connect.client.PermissionController
import androidx.lifecycle.lifecycleScope
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import org.json.JSONObject
import java.util.Calendar
import java.util.Locale

class MainActivity : ComponentActivity(), TextToSpeech.OnInitListener {

    private var webView: WebView? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var pendingSpeech: String? = null
    private var pendingFlush = true
    private var pendingRemoteStartJson: String? = null
    private lateinit var notificationManager: NotificationManager
    private lateinit var healthConnect: HealthConnectManager
    private val messageClient by lazy { Wearable.getMessageClient(this) }
    private val nodeClient by lazy { Wearable.getNodeClient(this) }
    private var receiverRegistered = false

    private val requestHealthPermissions = registerForActivityResult(
        PermissionController.createRequestPermissionResultContract()
    ) { granted ->
        lifecycleScope.launch {
            if (granted.containsAll(healthConnect.requiredPermissions)) {
                pushHealthSummaryToWeb()
                Toast.makeText(this@MainActivity, "Health Connect connected!", Toast.LENGTH_SHORT).show()
            } else {
                pushHealthJson(
                    JSONObject().put("statusMessage", "Health Connect permissions denied. Tap Connect to try again.")
                )
            }
        }
    }

    private val watchActionReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent?) {
            val action = intent?.action ?: return
            val jsAction = when (action) {
                ACTION_WATCH_START -> {
                    context.startActivity(
                        Intent(context, MainActivity::class.java)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    )
                    "start"
                }
                ACTION_WATCH_PAUSE -> "pause"
                ACTION_WATCH_RESUME -> "resume"
                ACTION_WATCH_NEXT -> "next"
                ACTION_WATCH_STOP -> {
                    clearWorkoutNotificationInternal()
                    "stop"
                }
                else -> null
            } ?: return
            evalJs("window.__dailymixWatchAction && window.__dailymixWatchAction('$jsAction', true);")
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        healthConnect = HealthConnectManager(this)
        notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        createNotificationChannel()
        registerWatchReceiver()

        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_POST_NOTIF)
        }

        val isDark = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        val bgColor = if (isDark) Color.parseColor("#0B1117") else Color.parseColor("#F8FAFC")

        window.statusBarColor = bgColor
        window.navigationBarColor = bgColor
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val decor = window.decorView
            decor.systemUiVisibility = if (isDark) {
                decor.systemUiVisibility and View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR.inv()
            } else {
                decor.systemUiVisibility or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
            }
        }

        tts = runCatching { TextToSpeech(applicationContext, this) }.getOrNull()

        val root = FrameLayout(this).apply { setBackgroundColor(bgColor) }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            root.setOnApplyWindowInsetsListener { v, insets ->
                val sysBars = insets.getInsets(
                    WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
                )
                v.setPadding(sysBars.left, sysBars.top, sysBars.right, sysBars.bottom)
                insets
            }
        } else {
            root.fitsSystemWindows = true
        }

        pendingRemoteStartJson = intent?.getStringExtra(PhoneWearListenerService.EXTRA_REMOTE_START)

        webView = WebView(this).apply {
            setBackgroundColor(bgColor)
            isVerticalScrollBarEnabled = false
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.databaseEnabled = true
            settings.allowFileAccess = true
            settings.mediaPlaybackRequiresUserGesture = false
            settings.cacheMode = WebSettings.LOAD_DEFAULT
            settings.textZoom = 100
            webChromeClient = WebChromeClient()
            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    checkWatchNodesAndPush()
                    pendingRemoteStartJson?.let { payload ->
                        pendingRemoteStartJson = null
                        dispatchRemoteStartToWeb(payload)
                    }
                }
            }
            addJavascriptInterface(AndroidBridge(this@MainActivity), "AndroidBridge")
        }

        root.addView(webView, FrameLayout.LayoutParams(-1, -1))
        setContentView(root)

        PhoneEventBus.listener = { event, payload ->
            runOnUiThread { handlePhoneBusEvent(event, payload) }
        }

        if (savedInstanceState == null) {
            webView?.loadUrl("file:///android_asset/www/index.html")
        } else {
            webView?.restoreState(savedInstanceState)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val extra = intent.getStringExtra(PhoneWearListenerService.EXTRA_REMOTE_START)
        if (!extra.isNullOrBlank()) {
            intent.removeExtra(PhoneWearListenerService.EXTRA_REMOTE_START)
            dispatchRemoteStartToWeb(extra)
        }
    }

    private fun handlePhoneBusEvent(event: String, payload: String) {
        when (event) {
            PhoneWearListenerService.EVENT_REMOTE_START -> dispatchRemoteStartToWeb(payload)
            PhoneWearListenerService.EVENT_CONTROL -> {
                runCatching {
                    val action = JSONObject(payload).optString("action")
                    if (action.isNotBlank()) {
                        evalJs("window.__dailymixWatchAction && window.__dailymixWatchAction('$action', true);")
                    }
                }
            }
            PhoneWearListenerService.EVENT_HEALTH_LIVE -> {
                val q = JSONObject.quote(payload)
                evalJs("window.__dailymixWatchLiveMetrics && window.__dailymixWatchLiveMetrics($q);")
            }
            PhoneWearListenerService.EVENT_SUMMARY -> {
                val q = JSONObject.quote(payload)
                evalJs("window.__dailymixWatchSummary && window.__dailymixWatchSummary($q);")
                lifecycleScope.launch { pushHealthSummaryToWeb() }
            }
        }
    }

    private fun dispatchRemoteStartToWeb(payload: String) {
        val q = JSONObject.quote(payload)
        evalJs("window.__dailymixRemoteStart && window.__dailymixRemoteStart($q);")
    }

    private fun evalJs(script: String) {
        runOnUiThread { webView?.evaluateJavascript(script, null) }
    }

    private fun checkWatchNodesAndPush() {
        lifecycleScope.launch {
            val node = runCatching { nodeClient.connectedNodes.await().firstOrNull() }.getOrNull()
            val obj = JSONObject().apply {
                put("connected", node != null)
                put("name", node?.displayName ?: "")
            }
            evalJs("window.__dailymixWatchStatus && window.__dailymixWatchStatus(${JSONObject.quote(obj.toString())});")
        }
    }

    private fun sendToWatch(path: String, jsonStr: String) {
        val bytes = jsonStr.toByteArray(Charsets.UTF_8)
        lifecycleScope.launch {
            runCatching {
                val nodes = nodeClient.connectedNodes.await()
                nodes.forEach { n ->
                    messageClient.sendMessage(n.id, path, bytes).await()
                }
            }
        }
    }

    private fun pushHealthJson(json: JSONObject) {
        evalJs("window.__dailymixOnHealthData && window.__dailymixOnHealthData(${JSONObject.quote(json.toString())});")
    }

    private suspend fun pushHealthSummaryToWeb() {
        val s = healthConnect.readTodaySummary()
        val obj = JSONObject().apply {
            put("statusMessage", s.statusMessage)
            put("connected", s.connected)
            if (s.steps != null) put("steps", s.steps)
            if (s.avgHr != null) put("avgHr", s.avgHr)
            if (s.calories != null) put("calories", s.calories)
        }
        pushHealthJson(obj)
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                CHANNEL_ID, "Live Workout & Watch Controls", NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Mirrors live workout progress with Start, Pause, Resume, Next & Stop controls."
                setShowBadge(false); enableVibration(false); setSound(null, null)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
            notificationManager.createNotificationChannel(ch)
        }
    }

    private fun registerWatchReceiver() {
        if (receiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(ACTION_WATCH_START); addAction(ACTION_WATCH_PAUSE)
            addAction(ACTION_WATCH_RESUME); addAction(ACTION_WATCH_NEXT); addAction(ACTION_WATCH_STOP)
        }
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(watchActionReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        else registerReceiver(watchActionReceiver, filter)
        receiverRegistered = true
    }

    private fun makeActionPendingIntent(action: String, reqCode: Int): PendingIntent =
        PendingIntent.getBroadcast(
            this, reqCode, Intent(action).setPackage(packageName),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

    private fun makeOpenAppPendingIntent(): PendingIntent =
        PendingIntent.getActivity(
            this, 100,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

    private fun canPostNotifications(): Boolean =
        Build.VERSION.SDK_INT < 33 || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    private fun showWatchReadyNotification(title: String, durationMin: Int) {
        if (!canPostNotifications()) return
        val b = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle("Lalit's Fitness Ready · $durationMin min")
            .setContentText("$title — tap Start")
            .setColor(Color.parseColor("#0D9488"))
            .setCategory(Notification.CATEGORY_WORKOUT)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setOnlyAlertOnce(true)
            .setContentIntent(makeOpenAppPendingIntent())
            .addAction(Notification.Action.Builder(android.R.drawable.ic_media_play, "Start", makeActionPendingIntent(ACTION_WATCH_START, 1)).build())
        notificationManager.notify(NOTIF_ID, b.build())
    }

    private fun updateWorkoutNotificationInternal(title: String, subtitle: String, progressPct: Int, isPaused: Boolean) {
        if (!canPostNotifications()) return
        val b = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(if (isPaused) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play)
            .setContentTitle(title).setContentText(subtitle)
            .setProgress(100, progressPct.coerceIn(0, 100), false)
            .setColor(Color.parseColor("#0D9488"))
            .setCategory(Notification.CATEGORY_WORKOUT)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setOnlyAlertOnce(true).setOngoing(true)
            .setContentIntent(makeOpenAppPendingIntent())
            .addAction(Notification.Action.Builder(if (isPaused) android.R.drawable.ic_media_play else android.R.drawable.ic_media_pause, if (isPaused) "Resume" else "Pause", makeActionPendingIntent(if (isPaused) ACTION_WATCH_RESUME else ACTION_WATCH_PAUSE, 2)).build())
            .addAction(Notification.Action.Builder(android.R.drawable.ic_media_next, "Next", makeActionPendingIntent(ACTION_WATCH_NEXT, 3)).build())
            .addAction(Notification.Action.Builder(android.R.drawable.ic_menu_close_clear_cancel, "Stop", makeActionPendingIntent(ACTION_WATCH_STOP, 4)).build())
        notificationManager.notify(NOTIF_ID, b.build())
    }

    private fun clearWorkoutNotificationInternal() { notificationManager.cancel(NOTIF_ID) }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS && tts != null) {
            runCatching {
                val res = tts!!.setLanguage(Locale.ENGLISH)
                if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) tts!!.setLanguage(Locale.US)
                tts!!.setSpeechRate(0.98f); tts!!.setPitch(0.98f)
                tts!!.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                ttsReady = true
                pendingSpeech?.let { speakInternal(it, pendingFlush); pendingSpeech = null }
            }
        }
    }

    private fun speakInternal(text: String, flush: Boolean) {
        val e = tts ?: return; if (text.isBlank()) return
        if (!ttsReady) { pendingSpeech = text; pendingFlush = flush; return }
        runCatching { e.speak(text.trim(), if (flush) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD, null, "dm_${System.nanoTime()}") }
    }

    private fun stopSpeakingInternal() { pendingSpeech = null; runCatching { tts?.stop() } }

    override fun onResume() {
        super.onResume()
        checkWatchNodesAndPush()
    }

    override fun onPause() { super.onPause(); stopSpeakingInternal() }

    override fun onDestroy() {
        PhoneEventBus.listener = null
        if (receiverRegistered) { runCatching { unregisterReceiver(watchActionReceiver) }; receiverRegistered = false }
        clearWorkoutNotificationInternal(); stopSpeakingInternal()
        runCatching { tts?.shutdown() }; tts = null
        webView?.destroy(); webView = null
        super.onDestroy()
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        val wv = webView
        if (wv != null) {
            wv.evaluateJavascript("(window.__dailymixHandleBack && window.__dailymixHandleBack()) ? 'HANDLED' : 'EXIT'") { result ->
                if (result == null || !result.contains("HANDLED")) runOnUiThread { super@MainActivity.onBackPressed() }
            }
        } else super.onBackPressed()
    }

    private inner class AndroidBridge(private val ctx: Context) {

        // --- Bidirectional Wearable Data Layer (Phone <-> Galaxy Watch 9) ---
        @JavascriptInterface
        fun notifyWatchStart(payloadJson: String) {
            sendToWatch(PhoneWearListenerService.PATH_START_ON_WATCH, payloadJson)
        }

        @JavascriptInterface
        fun notifyWatchControl(action: String, segIndex: Int) {
            val obj = JSONObject().put("action", action).put("segIndex", segIndex)
            sendToWatch(PhoneWearListenerService.PATH_CONTROL, obj.toString())
        }

        @JavascriptInterface
        fun notifyWatchSync(payloadJson: String) {
            sendToWatch(PhoneWearListenerService.PATH_CONTROL, payloadJson)
        }

        @JavascriptInterface
        fun checkWatchConnection() {
            checkWatchNodesAndPush()
        }

        @JavascriptInterface
        fun isHealthConnectAvailable(): Boolean = healthConnect.isAvailable()

        @JavascriptInterface
        fun connectHealthConnect() {
            runOnUiThread {
                if (!healthConnect.isAvailable()) healthConnect.openHealthConnectStoreOrSettings()
                else requestHealthPermissions.launch(healthConnect.requiredPermissions)
            }
        }

        @JavascriptInterface
        fun readHealthSummary() { lifecycleScope.launch { pushHealthSummaryToWeb() } }

        @JavascriptInterface
        fun syncWorkoutToHealthConnect(title: String, startEpochMs: Double, endEpochMs: Double, estimatedKcal: Double) {
            lifecycleScope.launch {
                val ok = runCatching {
                    healthConnect.writeWorkout(title, startEpochMs.toLong(), endEpochMs.toLong(), estimatedKcal)
                }.getOrDefault(false)
                runOnUiThread { if (ok) Toast.makeText(ctx, "Workout synced to Samsung Health!", Toast.LENGTH_SHORT).show() }
                pushHealthSummaryToWeb()
            }
        }

        @JavascriptInterface
        fun postWatchReadyNotification(title: String, durationMin: Int) {
            runOnUiThread { showWatchReadyNotification(title, durationMin) }
        }

        @JavascriptInterface
        fun updateWorkoutNotification(title: String, subtitle: String, progressPct: Int, isPaused: Boolean) {
            runOnUiThread { updateWorkoutNotificationInternal(title, subtitle, progressPct, isPaused) }
        }

        @JavascriptInterface
        fun clearWorkoutNotification() { runOnUiThread { clearWorkoutNotificationInternal() } }

        @JavascriptInterface
        fun speak(text: String, flush: Boolean) { runOnUiThread { speakInternal(text, flush) } }

        @JavascriptInterface
        fun stopSpeaking() { runOnUiThread { stopSpeakingInternal() } }

        @JavascriptInterface
        fun setKeepScreenOn(keepOn: Boolean) {
            runOnUiThread {
                if (keepOn) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }

        @JavascriptInterface
        fun vibrate(ms: Int) {
            runCatching {
                val v = ctx.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator ?: return
                if (v.hasVibrator()) v.vibrate(VibrationEffect.createOneShot(ms.coerceIn(15, 400).toLong(), VibrationEffect.DEFAULT_AMPLITUDE))
            }
        }

        @JavascriptInterface
        fun addCalendarEvent(title: String, description: String, hour: Int, minute: Int, durationMin: Int, byDayCsv: String): Boolean =
            runCatching {
                val start = Calendar.getInstance().apply {
                    set(Calendar.HOUR_OF_DAY, hour); set(Calendar.MINUTE, minute)
                    set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
                    if (timeInMillis < System.currentTimeMillis()) add(Calendar.DAY_OF_YEAR, 1)
                }
                val intent = Intent(Intent.ACTION_INSERT).setData(CalendarContract.Events.CONTENT_URI)
                    .putExtra(CalendarContract.Events.TITLE, title)
                    .putExtra(CalendarContract.Events.DESCRIPTION, description)
                    .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, start.timeInMillis)
                    .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, start.timeInMillis + (maxOf(5, durationMin) * 60_000L))
                if (byDayCsv.isNotBlank()) intent.putExtra(CalendarContract.Events.RRULE, "FREQ=WEEKLY;BYDAY=${byDayCsv.trim()}")
                startActivity(intent); true
            }.getOrDefault(false)
    }

    companion object {
        private const val CHANNEL_ID = "dailymix_workout_live"
        private const val NOTIF_ID = 1001
        private const val REQ_POST_NOTIF = 2001
        private const val ACTION_WATCH_START = "com.dailymix.workout.ACTION_WATCH_START"
        private const val ACTION_WATCH_PAUSE = "com.dailymix.workout.ACTION_WATCH_PAUSE"
        private const val ACTION_WATCH_RESUME = "com.dailymix.workout.ACTION_WATCH_RESUME"
        private const val ACTION_WATCH_NEXT = "com.dailymix.workout.ACTION_WATCH_NEXT"
        private const val ACTION_WATCH_STOP = "com.dailymix.workout.ACTION_WATCH_STOP"
    }
}
