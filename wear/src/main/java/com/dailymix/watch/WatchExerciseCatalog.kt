package com.dailymix.watch

import java.util.Calendar
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.random.Random

data class WatchExercise(
    val id: String,
    val name: String,
    val category: String,
    val phase: String, // warmup, main, cooldown
    val cue: String,
    val kcalPerMin: Double,
    val switchHalfway: Boolean = false
)

data class WorkoutSegment(
    val phase: String, // warmup, work, rest, cooldown
    val label: String,
    val exercise: WatchExercise,
    val nextExercise: WatchExercise?,
    val durationSec: Int
)

object WatchExerciseCatalog {

    val FOCUS_OPTIONS = listOf("Smart Mix", "Weight Loss", "Full Body", "Lower", "Upper", "Core", "Cardio", "Mobility")
    val INTENSITY_OPTIONS = listOf("Beginner", "Intermediate", "Hard")
    val REST_OPTIONS = listOf(0, 10, 15, 20, 30, 45, 60)

    private val WEEKLY_FOCUS = arrayOf(
        "Mobility",    // Sun
        "Full Body",   // Mon
        "Core",        // Tue
        "Lower",       // Wed
        "Upper",       // Thu
        "Weight Loss", // Fri
        "Full Body"    // Sat
    )

    val ALL: List<WatchExercise> = listOf(
        // Warm-Up
        WatchExercise("wu-cat-cow", "Cat-Cow Flow", "Mobility", "warmup", "Arch & round spine", 3.5),
        WatchExercise("wu-world-stretch", "World's Stretch", "Mobility", "warmup", "Lunge & twist chest", 4.5),
        WatchExercise("wu-arm-circles", "Arm Circles", "Mobility", "warmup", "Wide smooth sweeps", 3.5),
        WatchExercise("wu-hip-circles", "Hip Circles", "Mobility", "warmup", "Switch halfway", 3.5, true),
        WatchExercise("wu-torso-twist", "Torso Twists", "Mobility", "warmup", "Soft knees, easy turn", 4.0),
        WatchExercise("wu-inchworm", "Inchworm Walk", "Mobility", "warmup", "Walk out to plank", 6.0),
        WatchExercise("wu-march", "Brisk March", "Cardio", "warmup", "Knees up, arms reach", 5.5),
        WatchExercise("wu-ham-sweep", "Hamstring Scoops", "Mobility", "warmup", "Heel out, flat back", 3.5),

        // Lower Body
        WatchExercise("lo-air-squat", "Air Squats", "Lower", "main", "Hips back, chest tall", 7.5),
        WatchExercise("lo-sumo-squat", "Sumo Squats", "Lower", "main", "Wide stance, knees out", 7.5),
        WatchExercise("lo-rev-lunge", "Reverse Lunges", "Lower", "main", "Step back softly", 8.0),
        WatchExercise("lo-curtsy", "Curtsy Lunges", "Lower", "main", "Cross diagonally back", 7.5),
        WatchExercise("lo-bridge", "Glute Bridges", "Lower", "main", "Drive heels, squeeze", 5.5),
        WatchExercise("lo-sl-bridge", "Single-Leg Bridge", "Lower", "main", "Switch halfway", 6.5, true),
        WatchExercise("lo-wall-sit", "Wall Sit Hold", "Lower", "main", "90° knees, breathe", 6.5),
        WatchExercise("lo-calf-raise", "Calf Raises", "Lower", "main", "Slow 2s lower", 4.5),
        WatchExercise("lo-good-morning", "Good Mornings", "Lower", "main", "Hinge back, flat spine", 5.5),
        WatchExercise("lo-squat-pulse", "Squat Pulses", "Lower", "main", "Stay low & steady", 8.5),

        // Upper Body
        WatchExercise("up-pushup", "Push-Ups", "Upper", "main", "Elbows 45°, core tight", 8.0),
        WatchExercise("up-knee-pushup", "Knee Push-Ups", "Upper", "main", "Straight torso line", 6.5),
        WatchExercise("up-diamond", "Close Push-Ups", "Upper", "main", "Elbows tucked close", 8.5),
        WatchExercise("up-pike", "Pike Push-Ups", "Upper", "main", "Hips high, press up", 8.0),
        WatchExercise("up-wall-angel", "Wall Angels", "Upper", "main", "Back flat on wall", 4.0),
        WatchExercise("up-superman", "Y-T-W Pulls", "Upper", "main", "Squeeze shoulder blades", 5.0),
        WatchExercise("up-bear-hold", "Bear Plank", "Upper", "main", "Hover knees 1 inch", 6.5),
        WatchExercise("up-shoulder-tap", "Shoulder Taps", "Upper", "main", "Zero hip sway", 7.0),
        WatchExercise("up-crab-lift", "Reverse Table", "Upper", "main", "Open chest, lift hips", 6.0),

        // Core
        WatchExercise("co-plank", "Forearm Plank", "Core", "main", "Straight line, breathe", 5.5),
        WatchExercise("co-dead-bug", "Dead Bugs", "Core", "main", "Back pressed to floor", 5.0),
        WatchExercise("co-bird-dog", "Bird Dogs", "Core", "main", "Opposite arm & leg", 4.5),
        WatchExercise("co-side-plank", "Side Plank", "Core", "main", "Switch halfway", 5.5, true),
        WatchExercise("co-bicycle", "Bicycle Crunch", "Core", "main", "Slow shoulder twist", 7.0),
        WatchExercise("co-hollow", "Hollow Hold", "Core", "main", "Low back flat down", 6.5),
        WatchExercise("co-flutter", "Flutter Kicks", "Core", "main", "Small crisp kicks", 6.5),
        WatchExercise("co-heel-taps", "Heel Taps", "Core", "main", "Reach side to side", 5.0),

        // Cardio & Weight Loss high-burn moves
        WatchExercise("ca-step-jack", "Step Jacks", "Cardio", "main", "No-jump brisk rhythm", 6.5),
        WatchExercise("ca-shadow-box", "Shadow Boxing", "Cardio", "main", "Snap jab-cross guard", 8.5),
        WatchExercise("ca-skater", "Skater Steps", "Cardio", "main", "Glide side to side", 8.0),
        WatchExercise("ca-walk-burpee", "Walkout Burpee", "Cardio", "main", "Step back to plank", 8.5),
        WatchExercise("wl-fast-feet", "Fast Feet Shuffle", "Cardio", "main", "Quick light taps", 9.0),
        WatchExercise("wl-squat-reach", "Squat to Reach", "Lower", "main", "Drop low, drive tall", 8.5),
        WatchExercise("wl-knee-drive", "Alternating Knee Drive", "Cardio", "main", "Pump arms briskly", 9.0),
        WatchExercise("wl-broad-march", "Power Jack Reach", "Cardio", "main", "Wide step, arms high", 8.5),
        WatchExercise("wl-butt-kicks", "Fast Butt Kicks", "Cardio", "main", "Heels to glutes fast", 9.0),
        WatchExercise("wl-speed-jacks", "Speed Jacks", "Cardio", "main", "Crisp fast tempo", 9.5),

        // Cool-Down
        WatchExercise("cd-childs-pose", "Child's Pose", "Mobility", "cooldown", "Inhale 4s, exhale 6s", 2.5),
        WatchExercise("cd-figure4", "Figure-4 Stretch", "Mobility", "cooldown", "Switch halfway", 2.5, true),
        WatchExercise("cd-cobra", "Cobra Stretch", "Mobility", "cooldown", "Gentle chest lift", 2.5),
        WatchExercise("cd-down-dog", "Downward Dog", "Mobility", "cooldown", "Pedal heels softly", 3.0),
        WatchExercise("cd-neck-roll", "Shoulder Reset", "Mobility", "cooldown", "Slow neck tilts", 2.0)
    )

    fun resolveTodayFocus(selected: String): String {
        if (selected != "Smart Mix") return selected
        val day = Calendar.getInstance().get(Calendar.DAY_OF_WEEK) - 1 // 0=Sun..6=Sat
        return WEEKLY_FOCUS[day.coerceIn(0, 6)]
    }

    fun defaultRestForIntensity(intensity: String): Int = when (intensity) {
        "Beginner" -> 30
        "Hard" -> 15
        else -> 20 // Intermediate
    }

    private fun workRestForIntensity(intensity: String, restSecOverride: Int?): Pair<Int, Int> {
        val work = when (intensity) {
            "Beginner" -> 30
            "Hard" -> 45
            else -> 40
        }
        val rest = restSecOverride?.coerceIn(0, 120) ?: defaultRestForIntensity(intensity)
        return work to rest
    }

    fun buildPlan(
        minutes: Int,
        focusSetting: String,
        shuffleNonce: Int,
        intensity: String = "Intermediate",
        restSecOverride: Int? = null
    ): Pair<String, List<WorkoutSegment>> {
        val safeMin = min(120, max(1, minutes))
        val resolvedFocus = resolveTodayFocus(focusSetting)
        val (workSec, restSec) = workRestForIntensity(intensity, restSecOverride)
        val intervalSec = max(10, workSec + restSec)
        val cal = Calendar.getInstance()
        val seedStr = "${cal.get(Calendar.YEAR)}-${cal.get(Calendar.DAY_OF_YEAR)}-$resolvedFocus-$intensity-$restSec-$shuffleNonce"
        val rng = Random(seedStr.hashCode())

        val warmupCount = when {
            safeMin <= 4 -> 0
            safeMin <= 7 -> 1
            safeMin <= 20 -> 2
            safeMin <= 35 -> 3
            else -> 4
        }
        val cooldownCount = warmupCount

        val warmPool = ALL.filter { it.phase == "warmup" }.shuffled(rng)
        val coolPool = ALL.filter { it.phase == "cooldown" }.shuffled(rng)
        val warmups = warmPool.take(warmupCount)
        val cooldowns = coolPool.take(cooldownCount)

        val warmCoolSec = (warmupCount * 30) + (cooldownCount * 30)
        val mainBudgetSec = max(workSec, (safeMin * 60) - warmCoolSec)
        val totalSlots = max(1, (mainBudgetSec.toDouble() / intervalSec.toDouble()).roundToInt())

        val uniqueMainCount = when {
            totalSlots >= 40 -> min(12, ceil(totalSlots / 4.0).toInt())
            totalSlots >= 20 -> min(10, ceil(totalSlots / 3.0).toInt())
            totalSlots >= 10 -> ceil(totalSlots / 2.0).toInt()
            else -> totalSlots
        }

        val mainPool = if (resolvedFocus == "Mobility") {
            ALL.filter { it.category == "Mobility" && it !in warmups && it !in cooldowns }
        } else {
            ALL.filter { it.phase == "main" }
        }

        val order = when (resolvedFocus) {
            "Weight Loss" -> listOf("Cardio", "Lower", "Cardio", "Core", "Upper", "Cardio")
            "Full Body" -> listOf("Lower", "Upper", "Core", "Cardio")
            "Mobility" -> listOf("Mobility", "Core", "Lower", "Upper")
            else -> {
                val others = listOf("Lower", "Upper", "Core", "Cardio").filter { it != resolvedFocus }
                listOf(resolvedFocus, resolvedFocus, others[0], resolvedFocus, others[1], resolvedFocus, others[2])
            }
        }

        val selectedMain = mutableListOf<WatchExercise>()
        val usedIds = mutableSetOf<String>()
        var cursor = 0
        while (selectedMain.size < uniqueMainCount && cursor < 80) {
            val want = order[cursor % order.size]
            cursor++
            val cands = mainPool.filter { it.category == want && it.id !in usedIds }
                .ifEmpty { mainPool.filter { it.id !in usedIds } }
            if (cands.isEmpty()) break
            val pick = cands[rng.nextInt(cands.size)]
            selectedMain += pick
            usedIds += pick.id
        }

        val segments = mutableListOf<WorkoutSegment>()
        warmups.forEachIndexed { idx, ex ->
            val next = if (idx < warmups.lastIndex) warmups[idx + 1] else selectedMain.firstOrNull()
            segments += WorkoutSegment("warmup", "WARM-UP", ex, next, 30)
            if (restSec > 0 && next != null) {
                segments += WorkoutSegment("rest", if (idx < warmups.lastIndex) "REST" else "GET READY", ex, next, restSec)
            }
        }

        var remaining = totalSlots
        val effRounds = max(1, ceil(totalSlots.toDouble() / max(1, selectedMain.size)).toInt())
        for (r in 1..effRounds) {
            for (i in selectedMain.indices) {
                if (remaining <= 0) break
                val ex = selectedMain[i]
                val nextEx = if (remaining > 1) selectedMain[(i + 1) % selectedMain.size] else cooldowns.firstOrNull()
                segments += WorkoutSegment("work", "R$r · WORK", ex, nextEx, workSec)
                remaining--
                if (restSec > 0 && (remaining > 0 || cooldowns.isNotEmpty())) {
                    segments += WorkoutSegment("rest", "REST", ex, nextEx, restSec)
                }
            }
        }

        cooldowns.forEachIndexed { idx, ex ->
            val next = if (idx < cooldowns.lastIndex) cooldowns[idx + 1] else null
            segments += WorkoutSegment("cooldown", "COOL-DOWN", ex, next, 30)
        }

        return resolvedFocus to segments
    }
}
