package com.dailymix.watch

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.util.TypedValue
import android.view.Gravity
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.gms.wearable.PutDataMapRequest
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * DailyMix Watch (Wear OS) — works BOTH seamlessly synced with the DailyMix phone app
 * AND fully standalone when the phone isn't nearby!
 *
 * - Starting on Phone auto-starts Watch (with live HR & calorie sensors)
 * - Starting on Watch auto-starts Phone (with voice coach & animated male figure)
 * - Pause / Resume / Prev / Next / End sync both ways in real time
 * - Live Heart Rate & Calories stream to Phone every ~3 seconds
 * - Completed workout summary + HR samples persist via DataClient so Phone writes them
 *   straight into Health Connect -> Samsung Health even if disconnected mid-workout
 */
class MainActivity : ComponentActivity() {

    private lateinit var root: FrameLayout
    private lateinit var healthEngine: WatchHealthEngine
    private val prefs by lazy { getSharedPreferences("dailymix_watch_prefs", Context.MODE_PRIVATE) }
    private val handler = Handler(Looper.getMainLooper())
    private val messageClient by lazy { Wearable.getMessageClient(this) }
    private val nodeClient by lazy { Wearable.getNodeClient(this) }
    private val dataClient by lazy { Wearable.getDataClient(this) }

    private var selectedMinutes = 15
    private var selectedFocus = "Smart Mix"
    private var selectedIntensity = "Intermediate"
    private var selectedRestSec = 20
    private var shuffleNonce = 0
    private var weightKg = 70
    private var ageYears = 30
    private var completedCount = 0
    private var phoneConnectedName: String? = null

    private var activePlan: List<WorkoutSegment> = emptyList()
    private var activeFocusName = "Full Body"
    private var workoutStartEpochMs = 0L
    private var segIndex = 0
    private var remainingSec = 0
    private var segEndEpochMs = 0L
    private var lastSecondTicked = 0L
    private var elapsedTotalSec = 0
    private var isWorkoutActive = false
    private var isPaused = false
    private var lastHealth = WatchHealthSnapshot()
    private var lastLivePushMs = 0L

    // Active screen refs for flicker-free 1s updates
    private var ringView: RingTimerView? = null
    private var tvPhase: TextView? = null
    private var tvExName: TextView? = null
    private var tvCue: TextView? = null
    private var tvTimer: TextView? = null
    private var tvHr: TextView? = null
    private var tvCal: TextView? = null
    private var btnPause: TextView? = null

    private val tickRunnable = object : Runnable {
        override fun run() {
            if (!isWorkoutActive || isPaused) return
            val seg = activePlan.getOrNull(segIndex) ?: return

            val now = System.currentTimeMillis()
            val remMs = max(0L, segEndEpochMs - now)
            val nextRemSec = ceil(remMs / 1000.0).toInt()

            if (now - lastSecondTicked >= 1000L) {
                lastSecondTicked = now
                elapsedTotalSec += 1
                healthEngine.onSecondTick(seg.exercise.kcalPerMin, seg.phase == "rest")
            }

            // Push live Watch 9 HR & calories to Phone every 3 seconds
            if (now - lastLivePushMs >= 3000L) {
                lastLivePushMs = now
                sendLiveHealthToPhone()
            }

            if (nextRemSec <= 0) {
                if (segIndex < activePlan.lastIndex) {
                    segIndex += 1
                    val nextSeg = activePlan[segIndex]
                    remainingSec = nextSeg.durationSec
                    segEndEpochMs = now + nextSeg.durationSec * 1000L
                    buzz(if (nextSeg.phase == "rest") 140 else 90)
                    updateActiveScreen()
                } else {
                    finishWorkout(fromRemote = false)
                    return
                }
            } else if (nextRemSec != remainingSec) {
                remainingSec = nextRemSec
                if (seg.exercise.switchHalfway && seg.phase != "rest" && remainingSec == seg.durationSec / 2) {
                    buzz(120)
                    tvCue?.text = "Switch sides!"
                }
                if (remainingSec in 1..3) {
                    buzz(45)
                }
                updateActiveScreen()
            }

            handler.postDelayed(this, 250L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        selectedMinutes = prefs.getInt("duration", 15).coerceIn(1, 120)
        selectedFocus = prefs.getString("focus", "Smart Mix") ?: "Smart Mix"
        selectedIntensity = prefs.getString("intensity", "Intermediate") ?: "Intermediate"
        selectedRestSec = prefs.getInt("restSec", WatchExerciseCatalog.defaultRestForIntensity(selectedIntensity)).coerceIn(0, 120)
        weightKg = prefs.getInt("weightKg", 70).coerceIn(35, 180)
        ageYears = prefs.getInt("ageYears", 30).coerceIn(14, 90)
        completedCount = prefs.getInt("completedCount", 0)

        healthEngine = WatchHealthEngine(this) { snap ->
            runOnUiThread {
                lastHealth = snap
                if (isWorkoutActive) {
                    updateMetricsRow()
                }
            }
        }
        healthEngine.setProfile(weightKg.toDouble(), ageYears)

        root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        setContentView(root)

        WatchEventBus.listener = { event, payload ->
            runOnUiThread { handleRemoteEvent(event, payload) }
        }

        requestSensorPermissionsIfNeeded()
        checkPhoneConnection()

        val startExtra = intent?.getStringExtra(WatchWearListenerService.EXTRA_START_PAYLOAD)
        if (!startExtra.isNullOrBlank()) {
            intent?.removeExtra(WatchWearListenerService.EXTRA_START_PAYLOAD)
            handleRemoteStart(startExtra)
        } else {
            showSetupScreen()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val startExtra = intent.getStringExtra(WatchWearListenerService.EXTRA_START_PAYLOAD)
        if (!startExtra.isNullOrBlank()) {
            intent.removeExtra(WatchWearListenerService.EXTRA_START_PAYLOAD)
            handleRemoteStart(startExtra)
        }
    }

    private fun checkPhoneConnection() {
        lifecycleScope.launch {
            phoneConnectedName = runCatching {
                nodeClient.connectedNodes.await().firstOrNull()?.displayName
            }.getOrNull()
            if (!isWorkoutActive && root.childCount > 0) {
                runOnUiThread { if (!isWorkoutActive) showSetupScreen() }
            }
        }
    }

    private fun handleRemoteEvent(event: String, payload: String) {
        when (event) {
            WatchWearListenerService.EVENT_START -> handleRemoteStart(payload)
            WatchWearListenerService.EVENT_CONTROL -> handleRemoteControl(payload)
        }
    }

    private fun handleRemoteStart(payload: String) {
        runCatching {
            val obj = JSONObject(payload)
            val focus = obj.optString("focus", "Full Body")
            val durationMin = obj.optInt("durationMin", selectedMinutes).coerceIn(1, 120)
            val startMs = obj.optLong("startEpochMs", System.currentTimeMillis())
            val remoteRemMs = if (obj.has("remainingMs")) obj.optLong("remainingMs", -1L) else -1L
            val remoteIntensity = obj.optString("intensity", "")
            if (remoteIntensity in WatchExerciseCatalog.INTENSITY_OPTIONS) selectedIntensity = remoteIntensity
            if (obj.has("restSec")) selectedRestSec = obj.optInt("restSec", selectedRestSec).coerceIn(0, 120)
            val segArr = obj.optJSONArray("segments")

            val parsedSegs = mutableListOf<WorkoutSegment>()
            if (segArr != null && segArr.length() > 0) {
                for (i in 0 until segArr.length()) {
                    val s = segArr.getJSONObject(i)
                    val ex = WatchExercise(
                        id = s.optString("id", "ex-$i"),
                        name = s.optString("name", "Exercise"),
                        category = s.optString("category", focus),
                        phase = s.optString("phase", "work"),
                        cue = s.optString("cue", "Steady form"),
                        kcalPerMin = s.optDouble("kcalPerMin", 6.5),
                        switchHalfway = s.optBoolean("switchHalfway", false)
                    )
                    val nextName = s.optString("nextName", "")
                    val nextEx = if (nextName.isNotBlank()) ex.copy(name = nextName) else null
                    parsedSegs += WorkoutSegment(
                        phase = s.optString("phase", "work"),
                        label = s.optString("label", "WORK").uppercase(),
                        exercise = ex,
                        nextExercise = nextEx,
                        durationSec = max(5, s.optInt("durationSec", 30))
                    )
                }
            }

            selectedMinutes = durationMin
            if (parsedSegs.isNotEmpty()) {
                activeFocusName = focus
                activePlan = parsedSegs
                workoutStartEpochMs = startMs
                launchWorkoutUI(notifyPhone = false, initialRemainingMs = if (remoteRemMs > 0L) remoteRemMs else null)
            } else {
                startLocalWorkout(notifyPhone = false, focusOverride = focus)
            }
        }.onFailure {
            startLocalWorkout(notifyPhone = false)
        }
    }

    private fun handleRemoteControl(payload: String) {
        if (!isWorkoutActive) return
        runCatching {
            val obj = JSONObject(payload)
            when (obj.optString("action")) {
                "pause" -> if (!isPaused) togglePause(fromRemote = true)
                "resume" -> if (isPaused) togglePause(fromRemote = true)
                "sync" -> {
                    val idx = obj.optInt("segIndex", segIndex)
                    val remoteRemMs = obj.optLong("remainingMs", obj.optInt("remainingSec", remainingSec) * 1000L).coerceAtLeast(0L)
                    val remotePaused = obj.optBoolean("paused", isPaused)
                    val now = System.currentTimeMillis()
                    if (idx in activePlan.indices) {
                        val segChanged = idx != segIndex
                        segIndex = idx
                        if (remotePaused != isPaused) {
                            togglePause(fromRemote = true)
                        }
                        if (remotePaused) {
                            remainingSec = ceil(remoteRemMs / 1000.0).toInt()
                            segEndEpochMs = now + remoteRemMs
                        } else {
                            // Snap local deadline to Phone's authoritative remaining time (zero drift & clock-skew immune!)
                            val driftMs = kotlin.math.abs((segEndEpochMs - now) - remoteRemMs)
                            if (segChanged || driftMs > 450L) {
                                segEndEpochMs = now + remoteRemMs
                                remainingSec = max(0, ceil(remoteRemMs / 1000.0).toInt())
                            }
                        }
                        if (segChanged) buzz(if (activePlan[segIndex].phase == "rest") 110 else 60)
                        updateActiveScreen()
                    }
                }
                "next" -> {
                    val idx = obj.optInt("segIndex", segIndex + 1)
                    if (idx in activePlan.indices) {
                        segIndex = idx
                        remainingSec = activePlan[segIndex].durationSec
                        segEndEpochMs = System.currentTimeMillis() + remainingSec * 1000L
                        buzz(35)
                        updateActiveScreen()
                    } else if (segIndex < activePlan.lastIndex) {
                        segIndex += 1
                        remainingSec = activePlan[segIndex].durationSec
                        segEndEpochMs = System.currentTimeMillis() + remainingSec * 1000L
                        buzz(35)
                        updateActiveScreen()
                    } else {
                        finishWorkout(fromRemote = true)
                    }
                }
                "prev" -> {
                    val idx = obj.optInt("segIndex", max(0, segIndex - 1))
                    if (idx in activePlan.indices) {
                        segIndex = idx
                        remainingSec = activePlan[segIndex].durationSec
                        segEndEpochMs = System.currentTimeMillis() + remainingSec * 1000L
                        buzz(30)
                        updateActiveScreen()
                    }
                }
                "stop" -> finishWorkout(fromRemote = true)
            }
        }
    }

    private fun sendToPhone(path: String, json: JSONObject) {
        val bytes = json.toString().toByteArray(Charsets.UTF_8)
        lifecycleScope.launch {
            runCatching {
                val nodes = nodeClient.connectedNodes.await()
                nodes.forEach { node ->
                    messageClient.sendMessage(node.id, path, bytes).await()
                }
            }
        }
    }

    private fun sendLiveHealthToPhone() {
        val snap = lastHealth
        val obj = JSONObject().apply {
            put("bpm", snap.currentBpm)
            put("avgBpm", snap.avgBpm)
            put("maxBpm", snap.maxBpm)
            put("calories", snap.calories)
            put("source", snap.source)
            put("sensorActive", snap.sensorActive)
        }
        sendToPhone(WatchWearListenerService.PATH_HEALTH_LIVE, obj)
    }

    private fun sendSummaryToPhone(snap: WatchHealthSnapshot, endMs: Long) {
        val id = UUID.randomUUID().toString()
        val samplesArr = JSONArray()
        healthEngine.getHrSamplesCopy().forEach { (ts, bpm) ->
            samplesArr.put(JSONArray().put(ts).put(bpm))
        }
        val durationMin = max(1, (elapsedTotalSec / 60.0).roundToInt())
        val obj = JSONObject().apply {
            put("id", id)
            put("focus", activeFocusName)
            put("durationMin", durationMin)
            put("startEpochMs", if (workoutStartEpochMs > 0L) workoutStartEpochMs else endMs - (durationMin * 60_000L))
            put("endEpochMs", endMs)
            put("calories", snap.calories)
            put("avgBpm", snap.avgBpm)
            put("maxBpm", snap.maxBpm)
            put("source", snap.source)
            put("hrSamples", samplesArr)
        }
        val jsonStr = obj.toString()

        // 1. Send immediately if phone is connected
        sendToPhone(WatchWearListenerService.PATH_WORKOUT_SUMMARY, obj)

        // 2. Also store persistently via DataClient so it syncs automatically once back in Bluetooth range!
        lifecycleScope.launch {
            runCatching {
                val req = PutDataMapRequest.create("/dailymix/summary/$id").apply {
                    dataMap.putString("payload", jsonStr)
                    dataMap.putLong("timestamp", System.currentTimeMillis())
                }.asPutDataRequest().setUrgent()
                dataClient.putDataItem(req).await()
            }
        }
    }

    private fun requiredSensorPermissions(): Array<String> {
        val list = mutableListOf(Manifest.permission.BODY_SENSORS)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) list += Manifest.permission.ACTIVITY_RECOGNITION
        if (Build.VERSION.SDK_INT >= 33) list += Manifest.permission.POST_NOTIFICATIONS
        if (Build.VERSION.SDK_INT >= 36) list += "android.permission.health.READ_HEART_RATE"
        return list.toTypedArray()
    }

    private fun hasSensorPermission(): Boolean {
        val bodyOk = checkSelfPermission(Manifest.permission.BODY_SENSORS) == PackageManager.PERMISSION_GRANTED
        val hrOk = if (Build.VERSION.SDK_INT >= 36) {
            checkSelfPermission("android.permission.health.READ_HEART_RATE") == PackageManager.PERMISSION_GRANTED
        } else true
        return bodyOk || hrOk
    }

    private fun requestSensorPermissionsIfNeeded() {
        val missing = requiredSensorPermissions().filter {
            checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) {
            runCatching { requestPermissions(missing.toTypedArray(), 3001) }
        }
    }

    private fun savePrefs() {
        prefs.edit()
            .putInt("duration", selectedMinutes)
            .putString("focus", selectedFocus)
            .putString("intensity", selectedIntensity)
            .putInt("restSec", selectedRestSec)
            .putInt("weightKg", weightKg)
            .putInt("ageYears", ageYears)
            .putInt("completedCount", completedCount)
            .apply()
    }

    // ============================================================
    // SCREEN 1: SETUP / HOME
    // ============================================================
    private fun showSetupScreen() {
        isWorkoutActive = false
        isPaused = false
        handler.removeCallbacks(tickRunnable)
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        root.removeAllViews()

        val scroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            setBackgroundColor(Color.BLACK)
        }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(18), dp(22), dp(18), dp(34))
        }

        val resolved = WatchExerciseCatalog.resolveTodayFocus(selectedFocus)
        val linkText = if (phoneConnectedName != null) "● Phone linked" else "● Standalone mode"
        val linkColor = if (phoneConnectedName != null) "#10B981" else "#64748B"

        col.addView(label("LALIT'S FITNESS", 11f, "#14B8A6", true).apply { letterSpacing = 0.08f })
        col.addView(label("$resolved · ${completedCount} done", 11f, "#94A3B8", false).apply {
            setPadding(0, dp(2), 0, dp(2))
        })
        col.addView(label(linkText, 9.5f, linkColor, false).apply {
            setPadding(0, 0, 0, dp(8))
            setOnClickListener { checkPhoneConnection(); buzz(15) }
        })

        val startBtn = pillButton("START  ${selectedMinutes}m", "#14B8A6", "#042F2E", 14f, true).apply {
            setPadding(dp(24), dp(11), dp(24), dp(11))
            setOnClickListener { startLocalWorkout(notifyPhone = true) }
        }
        col.addView(startBtn)

        val durRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, dp(10), 0, dp(4))
        }
        val btnMinus = pillButton("−5", "#1E293B", "#F1F5F9", 12f, true).apply {
            setPadding(dp(12), dp(7), dp(12), dp(7))
            setOnClickListener {
                selectedMinutes = max(5, ((selectedMinutes - 1) / 5) * 5)
                savePrefs(); buzz(25); showSetupScreen()
            }
        }
        val tvDur = label("${selectedMinutes} min", 14f, "#FFFFFF", true).apply {
            setPadding(dp(10), 0, dp(10), 0)
            setOnClickListener {
                selectedMinutes = if (selectedMinutes >= 60) 5 else selectedMinutes + 1
                savePrefs(); buzz(20); showSetupScreen()
            }
        }
        val btnPlus = pillButton("+5", "#1E293B", "#F1F5F9", 12f, true).apply {
            setPadding(dp(12), dp(7), dp(12), dp(7))
            setOnClickListener {
                selectedMinutes = min(60, ((selectedMinutes / 5) + 1) * 5)
                savePrefs(); buzz(25); showSetupScreen()
            }
        }
        durRow.addView(btnMinus); durRow.addView(tvDur); durRow.addView(btnPlus)
        col.addView(durRow)

        col.addView(label("Tap time for +1 min", 9.5f, "#64748B", false).apply {
            setPadding(0, 0, 0, dp(8))
        })

        col.addView(pillButton("Focus: $selectedFocus", "#111827", "#E2E8F0", 11.5f, false, "#334155").apply {
            setPadding(dp(14), dp(8), dp(14), dp(8))
            setOnClickListener {
                val idx = WatchExerciseCatalog.FOCUS_OPTIONS.indexOf(selectedFocus)
                selectedFocus = WatchExerciseCatalog.FOCUS_OPTIONS[(idx + 1) % WatchExerciseCatalog.FOCUS_OPTIONS.size]
                savePrefs(); buzz(25); showSetupScreen()
            }
        })

        val levelColor = when (selectedIntensity) {
            "Beginner" -> "#10B981"
            "Hard" -> "#FB7185"
            else -> "#38BDF8"
        }
        col.addView(pillButton("Level: $selectedIntensity", "#111827", levelColor, 11.5f, true, "#334155").apply {
            setPadding(dp(14), dp(8), dp(14), dp(8))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(6) }
            setOnClickListener {
                val idx = WatchExerciseCatalog.INTENSITY_OPTIONS.indexOf(selectedIntensity)
                selectedIntensity = WatchExerciseCatalog.INTENSITY_OPTIONS[(idx + 1) % WatchExerciseCatalog.INTENSITY_OPTIONS.size]
                selectedRestSec = WatchExerciseCatalog.defaultRestForIntensity(selectedIntensity)
                savePrefs(); buzz(25); showSetupScreen()
            }
        })

        val restLabel = if (selectedRestSec == 0) "Rest: Off" else "Rest: ${selectedRestSec}s"
        col.addView(pillButton(restLabel, "#111827", "#F59E0B", 11.5f, false, "#334155").apply {
            setPadding(dp(14), dp(8), dp(14), dp(8))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(6) }
            setOnClickListener {
                val idx = WatchExerciseCatalog.REST_OPTIONS.indexOf(selectedRestSec)
                selectedRestSec = if (idx >= 0) {
                    WatchExerciseCatalog.REST_OPTIONS[(idx + 1) % WatchExerciseCatalog.REST_OPTIONS.size]
                } else {
                    20
                }
                savePrefs(); buzz(25); showSetupScreen()
            }
        })

        col.addView(pillButton("Shuffle Mix", "#0F172A", "#94A3B8", 11f, false, "#1E293B").apply {
            setPadding(dp(12), dp(7), dp(12), dp(7))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(6) }
            setOnClickListener { shuffleNonce += 1; buzz(30); showSetupScreen() }
        })

        col.addView(pillButton("${weightKg} kg · ${ageYears} yrs", "#0F172A", "#64748B", 10.5f, false, "#1E293B").apply {
            setPadding(dp(12), dp(6), dp(12), dp(6))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
            setOnClickListener {
                weightKg = if (weightKg >= 100) 50 else weightKg + 5
                healthEngine.setProfile(weightKg.toDouble(), ageYears)
                savePrefs(); buzz(20); showSetupScreen()
            }
        })

        val sensorText = if (hasSensorPermission()) "● Watch HR sensors ready" else "Tap to enable HR sensors"
        val sensorColor = if (hasSensorPermission()) "#10B981" else "#F59E0B"
        col.addView(label(sensorText, 10f, sensorColor, false).apply {
            setPadding(0, dp(8), 0, 0)
            setOnClickListener { requestSensorPermissionsIfNeeded(); buzz(20) }
        })

        scroll.addView(col)
        root.addView(scroll, FrameLayout.LayoutParams(-1, -1))
    }

    // ============================================================
    // SCREEN 2: ACTIVE WORKOUT
    // ============================================================
    private fun startLocalWorkout(notifyPhone: Boolean, focusOverride: String? = null) {
        val (resolved, segments) = WatchExerciseCatalog.buildPlan(
            selectedMinutes, focusOverride ?: selectedFocus, shuffleNonce, selectedIntensity, selectedRestSec
        )
        activeFocusName = resolved
        activePlan = segments
        workoutStartEpochMs = System.currentTimeMillis()
        launchWorkoutUI(notifyPhone = notifyPhone)
    }

    private fun launchWorkoutUI(notifyPhone: Boolean, initialRemainingMs: Long? = null) {
        segIndex = 0
        elapsedTotalSec = 0
        val now = System.currentTimeMillis()
        lastLivePushMs = 0L
        lastSecondTicked = now
        val firstDurMs = if (initialRemainingMs != null && initialRemainingMs > 0L) {
            initialRemainingMs
        } else {
            (activePlan.firstOrNull()?.durationSec ?: 30) * 1000L
        }
        remainingSec = max(1, ceil(firstDurMs / 1000.0).toInt())
        segEndEpochMs = now + firstDurMs
        isWorkoutActive = true
        isPaused = false
        lastHealth = WatchHealthSnapshot()

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        buzz(90)

        if (notifyPhone) {
            val segArr = JSONArray()
            activePlan.forEach { s ->
                segArr.put(JSONObject().apply {
                    put("id", s.exercise.id)
                    put("name", s.exercise.name)
                    put("category", s.exercise.category)
                    put("phase", s.phase)
                    put("label", s.label)
                    put("cue", s.exercise.cue)
                    put("durationSec", s.durationSec)
                    put("kcalPerMin", s.exercise.kcalPerMin)
                    put("nextName", s.nextExercise?.name ?: "")
                })
            }
            sendToPhone(
                WatchWearListenerService.PATH_START_ON_PHONE,
                JSONObject().apply {
                    put("focus", activeFocusName)
                    put("durationMin", selectedMinutes)
                    put("intensity", selectedIntensity)
                    put("restSec", selectedRestSec)
                    put("startEpochMs", workoutStartEpochMs)
                    put("remainingMs", firstDurMs)
                    put("segments", segArr)
                }
            )
        }

        lifecycleScope.launch { healthEngine.startSession() }
        buildActiveScreen()
        handler.removeCallbacks(tickRunnable)
        handler.postDelayed(tickRunnable, 250L)
    }

    private fun buildActiveScreen() {
        root.removeAllViews()
        ringView = RingTimerView(this)
        root.addView(ringView, FrameLayout.LayoutParams(-1, -1))

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(20), dp(18), dp(20), dp(18))
        }

        tvPhase = label("", 10f, "#14B8A6", true).apply { letterSpacing = 0.06f }
        tvExName = label("", 15.5f, "#FFFFFF", true).apply {
            maxLines = 2; gravity = Gravity.CENTER; setPadding(0, dp(2), 0, 0)
        }
        tvCue = label("", 10f, "#94A3B8", false).apply { maxLines = 1; gravity = Gravity.CENTER }
        tvTimer = label("00:30", 30f, "#FFFFFF", true).apply {
            fontFeatureSettings = "tnum"; setPadding(0, dp(2), 0, dp(2))
        }

        val metricsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER; setPadding(0, dp(1), 0, dp(7))
        }
        tvHr = label("♥ --", 11.5f, "#FB7185", true).apply {
            fontFeatureSettings = "tnum"; setPadding(0, 0, dp(10), 0)
        }
        tvCal = label("🔥 0 kcal", 11.5f, "#F59E0B", true).apply { fontFeatureSettings = "tnum" }
        metricsRow.addView(tvHr); metricsRow.addView(tvCal)

        val ctrlRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
        }
        val btnPrev = pillButton("⏮", "#1E293B", "#E2E8F0", 13f, true).apply {
            setPadding(dp(11), dp(7), dp(11), dp(7))
            setOnClickListener {
                if (segIndex > 0) {
                    segIndex -= 1
                    remainingSec = activePlan[segIndex].durationSec
                    segEndEpochMs = System.currentTimeMillis() + remainingSec * 1000L
                    buzz(30)
                    updateActiveScreen()
                    sendToPhone(WatchWearListenerService.PATH_CONTROL, JSONObject().put("action", "prev").put("segIndex", segIndex))
                }
            }
        }
        btnPause = pillButton("Pause", "#14B8A6", "#042F2E", 12f, true).apply {
            setPadding(dp(16), dp(8), dp(16), dp(8))
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(6); rightMargin = dp(6) }
            setOnClickListener { togglePause(fromRemote = false) }
        }
        val btnNext = pillButton("⏭", "#1E293B", "#E2E8F0", 13f, true).apply {
            setPadding(dp(11), dp(7), dp(11), dp(7))
            setOnClickListener {
                if (segIndex < activePlan.lastIndex) {
                    segIndex += 1
                    remainingSec = activePlan[segIndex].durationSec
                    segEndEpochMs = System.currentTimeMillis() + remainingSec * 1000L
                    buzz(35)
                    updateActiveScreen()
                    sendToPhone(WatchWearListenerService.PATH_CONTROL, JSONObject().put("action", "next").put("segIndex", segIndex))
                } else {
                    finishWorkout(fromRemote = false)
                }
            }
        }
        ctrlRow.addView(btnPrev); ctrlRow.addView(btnPause); ctrlRow.addView(btnNext)

        val btnEnd = label("End", 10.5f, "#64748B", true).apply {
            setPadding(dp(12), dp(6), dp(12), dp(2))
            setOnClickListener { finishWorkout(fromRemote = false) }
        }

        col.addView(tvPhase); col.addView(tvExName); col.addView(tvCue)
        col.addView(tvTimer); col.addView(metricsRow); col.addView(ctrlRow); col.addView(btnEnd)
        root.addView(col, FrameLayout.LayoutParams(-1, -1))
        updateActiveScreen()
    }

    private fun togglePause(fromRemote: Boolean) {
        val now = System.currentTimeMillis()
        if (!isPaused) {
            remainingSec = max(0, ceil(max(0L, segEndEpochMs - now) / 1000.0).toInt())
        } else {
            segEndEpochMs = now + max(1, remainingSec) * 1000L
            lastSecondTicked = now
        }
        isPaused = !isPaused
        buzz(if (isPaused) 60 else 45)
        lifecycleScope.launch {
            if (isPaused) healthEngine.pauseSession() else healthEngine.resumeSession()
        }
        if (!isPaused) {
            handler.removeCallbacks(tickRunnable)
            handler.postDelayed(tickRunnable, 250L)
        }
        if (!fromRemote) {
            sendToPhone(
                WatchWearListenerService.PATH_CONTROL,
                JSONObject().put("action", if (isPaused) "pause" else "resume")
            )
        }
        updateActiveScreen()
    }

    private fun updateActiveScreen() {
        val seg = activePlan.getOrNull(segIndex) ?: return
        val colorHex = when (seg.phase) {
            "warmup" -> "#38BDF8"
            "rest" -> "#10B981"
            "cooldown" -> "#F59E0B"
            else -> "#14B8A6"
        }
        val segFrac = remainingSec.toFloat() / max(1, seg.durationSec).toFloat()
        val totalFrac = (segIndex + (1f - segFrac)) / max(1, activePlan.size).toFloat()

        ringView?.setState(segFrac, totalFrac, colorHex)
        tvPhase?.text = if (isPaused) "PAUSED" else "${segIndex + 1}/${activePlan.size} · ${seg.label}"
        tvPhase?.setTextColor(Color.parseColor(if (isPaused) "#F59E0B" else colorHex))

        val displayEx = if (seg.phase == "rest" && seg.nextExercise != null) seg.nextExercise else seg.exercise
        tvExName?.text = displayEx.name
        tvCue?.text = if (seg.phase == "rest") "Next up — breathe" else displayEx.cue
        tvTimer?.text = formatTime(remainingSec)
        btnPause?.text = if (isPaused) "Resume" else "Pause"
        updateMetricsRow()
    }

    private fun updateMetricsRow() {
        tvHr?.text = if (lastHealth.currentBpm > 0) "♥ ${lastHealth.currentBpm}" else "♥ --"
        val prefix = if (lastHealth.source == "Watch") "🔥" else "~"
        tvCal?.text = "$prefix ${lastHealth.calories.roundToInt()} kcal"
    }

    // ============================================================
    // SCREEN 3: SUMMARY (Sends real HR + Calories to Phone -> Samsung Health)
    // ============================================================
    private fun finishWorkout(fromRemote: Boolean) {
        if (!isWorkoutActive) return
        isWorkoutActive = false
        isPaused = false
        handler.removeCallbacks(tickRunnable)
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        buzz(200)

        completedCount += 1
        savePrefs()
        val endMs = System.currentTimeMillis()

        if (!fromRemote) {
            sendToPhone(WatchWearListenerService.PATH_CONTROL, JSONObject().put("action", "stop"))
        }

        lifecycleScope.launch {
            val finalSnap = healthEngine.endSession()
            sendSummaryToPhone(finalSnap, endMs)
            runOnUiThread { showSummaryScreen(finalSnap) }
        }
    }

    private fun showSummaryScreen(snap: WatchHealthSnapshot) {
        root.removeAllViews()
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setPadding(dp(22), dp(22), dp(22), dp(22))
        }
        col.addView(label("WORKOUT DONE", 11f, "#10B981", true).apply { letterSpacing = 0.08f })
        col.addView(label("${snap.calories.roundToInt()} kcal", 28f, "#F59E0B", true).apply {
            fontFeatureSettings = "tnum"; setPadding(0, dp(4), 0, dp(2))
        })
        col.addView(label("Source: ${snap.source} · Synced to phone", 9.5f, "#94A3B8", false).apply {
            setPadding(0, 0, 0, dp(8))
        })
        val hrLine = if (snap.avgBpm > 0) "Avg ${snap.avgBpm} · Max ${snap.maxBpm} bpm" else "No HR data recorded"
        col.addView(label("${formatTime(elapsedTotalSec)} · $activeFocusName", 12f, "#E2E8F0", true))
        col.addView(label(hrLine, 11f, "#FB7185", false).apply { setPadding(0, dp(3), 0, dp(12)) })
        col.addView(pillButton("Done", "#14B8A6", "#042F2E", 13f, true).apply {
            setPadding(dp(24), dp(10), dp(24), dp(10))
            setOnClickListener { showSetupScreen() }
        })
        root.addView(col, FrameLayout.LayoutParams(-1, -1))
    }

    override fun onResume() {
        super.onResume()
        if (isWorkoutActive && !isPaused) {
            val remMs = max(0L, segEndEpochMs - System.currentTimeMillis())
            remainingSec = max(0, ceil(remMs / 1000.0).toInt())
            updateActiveScreen()
            handler.removeCallbacks(tickRunnable)
            handler.postDelayed(tickRunnable, 100L)
        }
    }

    override fun onDestroy() {
        WatchEventBus.listener = null
        handler.removeCallbacks(tickRunnable)
        if (isWorkoutActive) lifecycleScope.launch { healthEngine.endSession() }
        super.onDestroy()
    }

    private fun formatTime(sec: Int): String = "%02d:%02d".format(max(0, sec) / 60, max(0, sec) % 60)

    private fun buzz(ms: Long) {
        runCatching {
            val v = getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator ?: return
            if (v.hasVibrator()) v.vibrate(VibrationEffect.createOneShot(ms.coerceIn(15, 300), VibrationEffect.DEFAULT_AMPLITUDE))
        }
    }

    private fun label(text: String, sp: Float, hexColor: String, bold: Boolean): TextView =
        TextView(this).apply {
            this.text = text
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
            setTextColor(Color.parseColor(hexColor))
            typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            gravity = Gravity.CENTER
        }

    private fun pillButton(text: String, bgHex: String, fgHex: String, sp: Float, bold: Boolean, strokeHex: String? = null): TextView =
        TextView(this).apply {
            this.text = text
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
            setTextColor(Color.parseColor(fgHex))
            typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(99).toFloat()
                setColor(Color.parseColor(bgHex))
                if (strokeHex != null) setStroke(dp(1), Color.parseColor(strokeHex))
            }
        }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
}
