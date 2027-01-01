package com.dailymix.watch

import android.Manifest
import android.app.Activity
import android.content.Context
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
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Fully standalone Wear OS app for Galaxy Watch 9 (zero phone connection required).
 * - Mixes bodyweight workouts daily with manual or 5-minute duration selection
 * - Full wrist controls: Start, Pause/Resume, Next, Previous, End
 * - Tracks real-time Heart Rate & Calories using Wear OS Health Services ExerciseClient
 */
class MainActivity : ComponentActivity() {

    private lateinit var root: FrameLayout
    private lateinit var healthEngine: WatchHealthEngine
    private val prefs by lazy { getSharedPreferences("dailymix_watch_prefs", Context.MODE_PRIVATE) }
    private val handler = Handler(Looper.getMainLooper())

    private var selectedMinutes = 15
    private var selectedFocus = "Smart Mix"
    private var shuffleNonce = 0
    private var weightKg = 70
    private var ageYears = 30
    private var completedCount = 0

    private var activePlan: List<WorkoutSegment> = emptyList()
    private var activeFocusName = "Full Body"
    private var segIndex = 0
    private var remainingSec = 0
    private var elapsedTotalSec = 0
    private var isWorkoutActive = false
    private var isPaused = false
    private var lastHealth = WatchHealthSnapshot()

    // Active screen view refs for flicker-free 1s updates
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

            remainingSec -= 1
            elapsedTotalSec += 1
            healthEngine.onSecondTick(seg.exercise.kcalPerMin, seg.phase == "rest")

            // Halfway haptic buzz for unilateral/switch-side exercises
            if (seg.exercise.switchHalfway && seg.phase != "rest" && remainingSec == seg.durationSec / 2) {
                buzz(120)
                tvCue?.text = "Switch sides!"
            }

            // Crisp countdown buzzes at 3, 2, 1
            if (remainingSec in 1..3) {
                buzz(45)
            }

            if (remainingSec <= 0) {
                if (segIndex < activePlan.lastIndex) {
                    segIndex += 1
                    remainingSec = activePlan[segIndex].durationSec
                    buzz(if (activePlan[segIndex].phase == "rest") 140 else 90)
                } else {
                    finishWorkout()
                    return
                }
            }

            updateActiveScreen()
            handler.postDelayed(this, 1000L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        selectedMinutes = prefs.getInt("duration", 15).coerceIn(1, 120)
        selectedFocus = prefs.getString("focus", "Smart Mix") ?: "Smart Mix"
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

        root = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
        }
        setContentView(root)

        requestSensorPermissionsIfNeeded()
        showSetupScreen()
    }

    private fun requiredSensorPermissions(): Array<String> {
        val list = mutableListOf(Manifest.permission.BODY_SENSORS)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            list += Manifest.permission.ACTIVITY_RECOGNITION
        }
        if (Build.VERSION.SDK_INT >= 36) {
            list += "android.permission.health.READ_HEART_RATE"
        }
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
            .putInt("weightKg", weightKg)
            .putInt("ageYears", ageYears)
            .putInt("completedCount", completedCount)
            .apply()
    }

    // ============================================================
    // SCREEN 1: SETUP / HOME (Round AMOLED scrollable layout)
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

        col.addView(label("DAILYMIX WATCH", 11f, "#14B8A6", true).apply {
            letterSpacing = 0.08f
        })
        col.addView(label("$resolved · ${completedCount} done", 11f, "#94A3B8", false).apply {
            setPadding(0, dp(2), 0, dp(8))
        })

        // Big Teal START Button right near center thumb reach
        val startBtn = pillButton("START  ${selectedMinutes}m", "#14B8A6", "#042F2E", 14f, true).apply {
            setPadding(dp(24), dp(11), dp(24), dp(11))
            setOnClickListener { startWorkout() }
        }
        col.addView(startBtn)

        // Duration - / 5-min jump / + stepper row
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
                // Single tap cycles +1 min for fine manual control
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
        durRow.addView(btnMinus)
        durRow.addView(tvDur)
        durRow.addView(btnPlus)
        col.addView(durRow)

        col.addView(label("Tap time for +1 min", 9.5f, "#64748B", false).apply {
            setPadding(0, 0, 0, dp(8))
        })

        // Focus Cycle + Shuffle Row
        val focusBtn = pillButton("Focus: $selectedFocus", "#111827", "#E2E8F0", 11.5f, false, "#334155").apply {
            setPadding(dp(14), dp(8), dp(14), dp(8))
            setOnClickListener {
                val idx = WatchExerciseCatalog.FOCUS_OPTIONS.indexOf(selectedFocus)
                selectedFocus = WatchExerciseCatalog.FOCUS_OPTIONS[(idx + 1) % WatchExerciseCatalog.FOCUS_OPTIONS.size]
                savePrefs(); buzz(25); showSetupScreen()
            }
        }
        col.addView(focusBtn)

        val shuffleBtn = pillButton("Shuffle Mix", "#0F172A", "#94A3B8", 11f, false, "#1E293B").apply {
            setPadding(dp(12), dp(7), dp(12), dp(7))
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(6) }
            layoutParams = lp
            setOnClickListener {
                shuffleNonce += 1
                buzz(30)
                showSetupScreen()
            }
        }
        col.addView(shuffleBtn)

        // User Weight / Age for accurate HR calorie calculation
        val profileBtn = pillButton("${weightKg} kg · ${ageYears} yrs", "#0F172A", "#64748B", 10.5f, false, "#1E293B").apply {
            setPadding(dp(12), dp(6), dp(12), dp(6))
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
            layoutParams = lp
            setOnClickListener {
                weightKg = if (weightKg >= 100) 50 else weightKg + 5
                healthEngine.setProfile(weightKg.toDouble(), ageYears)
                savePrefs(); buzz(20); showSetupScreen()
            }
        }
        col.addView(profileBtn)

        val sensorText = if (hasSensorPermission()) "● Watch HR & Calorie sensors ready" else "Tap to enable Watch HR sensors"
        val sensorColor = if (hasSensorPermission()) "#10B981" else "#F59E0B"
        col.addView(label(sensorText, 10f, sensorColor, false).apply {
            setPadding(0, dp(8), 0, 0)
            setOnClickListener {
                requestSensorPermissionsIfNeeded()
                buzz(20)
            }
        })

        scroll.addView(col)
        root.addView(
            scroll,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
    }

    // ============================================================
    // SCREEN 2: ACTIVE WORKOUT (Full-round AMOLED + live bezel ring)
    // ============================================================
    private fun startWorkout() {
        val (resolved, segments) = WatchExerciseCatalog.buildPlan(selectedMinutes, selectedFocus, shuffleNonce)
        activeFocusName = resolved
        activePlan = segments
        segIndex = 0
        elapsedTotalSec = 0
        remainingSec = activePlan.firstOrNull()?.durationSec ?: 30
        isWorkoutActive = true
        isPaused = false
        lastHealth = WatchHealthSnapshot()

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        buzz(90)

        lifecycleScope.launch { healthEngine.startSession() }
        buildActiveScreen()
        handler.removeCallbacks(tickRunnable)
        handler.postDelayed(tickRunnable, 1000L)
    }

    private fun buildActiveScreen() {
        root.removeAllViews()

        ringView = RingTimerView(this)
        root.addView(
            ringView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(20), dp(18), dp(20), dp(18))
        }

        tvPhase = label("", 10f, "#14B8A6", true).apply {
            letterSpacing = 0.06f
        }
        tvExName = label("", 15.5f, "#FFFFFF", true).apply {
            maxLines = 2
            gravity = Gravity.CENTER
            setPadding(0, dp(2), 0, 0)
        }
        tvCue = label("", 10f, "#94A3B8", false).apply {
            maxLines = 1
            gravity = Gravity.CENTER
        }
        tvTimer = label("00:30", 30f, "#FFFFFF", true).apply {
            fontFeatureSettings = "tnum"
            setPadding(0, dp(2), 0, dp(2))
        }

        // Live Heart Rate + Watch Calories row
        val metricsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, dp(1), 0, dp(7))
        }
        tvHr = label("♥ --", 11.5f, "#FB7185", true).apply {
            fontFeatureSettings = "tnum"
            setPadding(0, 0, dp(10), 0)
        }
        tvCal = label("🔥 0 kcal", 11.5f, "#F59E0B", true).apply {
            fontFeatureSettings = "tnum"
        }
        metricsRow.addView(tvHr)
        metricsRow.addView(tvCal)

        // Thumb-friendly wrist controls: Prev | Pause | Next
        val ctrlRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        val btnPrev = pillButton("⏮", "#1E293B", "#E2E8F0", 13f, true).apply {
            setPadding(dp(11), dp(7), dp(11), dp(7))
            setOnClickListener {
                if (segIndex > 0) {
                    segIndex -= 1
                    remainingSec = activePlan[segIndex].durationSec
                    buzz(30)
                    updateActiveScreen()
                }
            }
        }
        btnPause = pillButton("Pause", "#14B8A6", "#042F2E", 12f, true).apply {
            setPadding(dp(16), dp(8), dp(16), dp(8))
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                leftMargin = dp(6)
                rightMargin = dp(6)
            }
            layoutParams = lp
            setOnClickListener { togglePause() }
        }
        val btnNext = pillButton("⏭", "#1E293B", "#E2E8F0", 13f, true).apply {
            setPadding(dp(11), dp(7), dp(11), dp(7))
            setOnClickListener {
                if (segIndex < activePlan.lastIndex) {
                    segIndex += 1
                    remainingSec = activePlan[segIndex].durationSec
                    buzz(35)
                    updateActiveScreen()
                } else {
                    finishWorkout()
                }
            }
        }
        ctrlRow.addView(btnPrev)
        ctrlRow.addView(btnPause)
        ctrlRow.addView(btnNext)

        val btnEnd = label("End", 10.5f, "#64748B", true).apply {
            setPadding(dp(12), dp(6), dp(12), dp(2))
            setOnClickListener { finishWorkout() }
        }

        col.addView(tvPhase)
        col.addView(tvExName)
        col.addView(tvCue)
        col.addView(tvTimer)
        col.addView(metricsRow)
        col.addView(ctrlRow)
        col.addView(btnEnd)

        root.addView(
            col,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        updateActiveScreen()
    }

    private fun togglePause() {
        isPaused = !isPaused
        buzz(if (isPaused) 60 else 45)
        lifecycleScope.launch {
            if (isPaused) healthEngine.pauseSession()
            else healthEngine.resumeSession()
        }
        if (!isPaused) {
            handler.removeCallbacks(tickRunnable)
            handler.postDelayed(tickRunnable, 1000L)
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
        val hrText = if (lastHealth.currentBpm > 0) "♥ ${lastHealth.currentBpm}" else "♥ --"
        val prefix = if (lastHealth.source == "Watch") "🔥" else "~"
        tvHr?.text = hrText
        tvCal?.text = "$prefix ${lastHealth.calories.roundToInt()} kcal"
    }

    // ============================================================
    // SCREEN 3: SUMMARY (Calories & HR from Watch Sensors)
    // ============================================================
    private fun finishWorkout() {
        if (!isWorkoutActive) return
        isWorkoutActive = false
        isPaused = false
        handler.removeCallbacks(tickRunnable)
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        buzz(200)

        completedCount += 1
        savePrefs()

        lifecycleScope.launch {
            val finalSnap = healthEngine.endSession()
            runOnUiThread { showSummaryScreen(finalSnap) }
        }
    }

    private fun showSummaryScreen(snap: WatchHealthSnapshot) {
        root.removeAllViews()
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(22), dp(22), dp(22), dp(22))
        }

        col.addView(label("WORKOUT DONE", 11f, "#10B981", true).apply {
            letterSpacing = 0.08f
        })
        col.addView(label("${snap.calories.roundToInt()} kcal", 28f, "#F59E0B", true).apply {
            fontFeatureSettings = "tnum"
            setPadding(0, dp(4), 0, dp(2))
        })
        col.addView(label("Source: ${snap.source}", 10f, "#64748B", false).apply {
            setPadding(0, 0, 0, dp(8))
        })

        val durStr = formatTime(elapsedTotalSec)
        val hrLine = if (snap.avgBpm > 0) "Avg ${snap.avgBpm} · Max ${snap.maxBpm} bpm" else "No HR data recorded"
        col.addView(label("$durStr · $activeFocusName", 12f, "#E2E8F0", true))
        col.addView(label(hrLine, 11f, "#FB7185", false).apply {
            setPadding(0, dp(3), 0, dp(12))
        })

        val doneBtn = pillButton("Done", "#14B8A6", "#042F2E", 13f, true).apply {
            setPadding(dp(24), dp(10), dp(24), dp(10))
            setOnClickListener { showSetupScreen() }
        }
        col.addView(doneBtn)

        root.addView(
            col,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
    }

    override fun onDestroy() {
        handler.removeCallbacks(tickRunnable)
        if (isWorkoutActive) {
            lifecycleScope.launch { healthEngine.endSession() }
        }
        super.onDestroy()
    }

    // --- UI & Haptic Helpers ---
    private fun formatTime(sec: Int): String {
        val s = max(0, sec)
        return "%02d:%02d".format(s / 60, s % 60)
    }

    private fun buzz(ms: Long) {
        runCatching {
            val v = getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator ?: return
            if (v.hasVibrator()) {
                v.vibrate(VibrationEffect.createOneShot(ms.coerceIn(15, 300), VibrationEffect.DEFAULT_AMPLITUDE))
            }
        }
    }

    private fun label(text: String, sp: Float, hexColor: String, bold: Boolean): TextView {
        return TextView(this).apply {
            this.text = text
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
            setTextColor(Color.parseColor(hexColor))
            typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            gravity = Gravity.CENTER
        }
    }

    private fun pillButton(
        text: String,
        bgHex: String,
        fgHex: String,
        sp: Float,
        bold: Boolean,
        strokeHex: String? = null
    ): TextView {
        return TextView(this).apply {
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
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
}
