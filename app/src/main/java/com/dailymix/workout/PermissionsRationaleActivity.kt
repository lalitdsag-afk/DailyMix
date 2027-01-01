package com.dailymix.workout

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * Privacy rationale dialog required by Android Health Connect.
 * Shown when a user taps "Privacy Policy" inside Health Connect permissions.
 */
class PermissionsRationaleActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val scroll = ScrollView(this)
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (24 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad, pad, pad)
        }

        val title = TextView(this).apply {
            text = "Lalit's Fitness & Health Connect Privacy"
            textSize = 20f
            setTextColor(Color.parseColor("#0F172A"))
            setPadding(0, 0, 0, 16)
        }

        val body = TextView(this).apply {
            text = """
                Lalit's Fitness uses Android Health Connect to sync your workouts two-way with Samsung Health and your Galaxy Watch 9:

                • Writes completed Lalit's Fitness bodyweight workouts (ExerciseSessionRecord & TotalCaloriesBurnedRecord) so they appear automatically in Samsung Health.
                • Reads your today's Steps, Heart Rate (bpm), and Active Calories recorded by Samsung Health / Galaxy Watch 9 to display them inside the Progress tab.

                All workout data stays locally on your device. Lalit's Fitness does not upload, sell, or share your health data with any external servers.
            """.trimIndent()
            textSize = 15f
            setLineSpacing(6f, 1.15f)
            setTextColor(Color.parseColor("#334155"))
            setPadding(0, 0, 0, 24)
        }

        val closeBtn = Button(this).apply {
            text = "Close"
            setOnClickListener { finish() }
        }

        container.addView(title)
        container.addView(body)
        container.addView(closeBtn)
        scroll.addView(container)
        setContentView(scroll)
    }
}
