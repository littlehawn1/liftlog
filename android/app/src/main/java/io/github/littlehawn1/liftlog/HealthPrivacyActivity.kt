package io.github.littlehawn1.liftlog

import android.os.Bundle
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity

/** Shown by Health Connect when someone asks why Lift Log wants access (Health Connect requires this screen). */
class HealthPrivacyActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (20 * resources.displayMetrics.density).toInt()
        val text = TextView(this).apply {
            setPadding(pad, pad, pad, pad)
            textSize = 16f
            text = "Lift Log and Health Connect\n\n" +
                "Lift Log only writes to Health Connect, and only when you send a workout (or turn on automatic sending in Profile).\n\n" +
                "What it writes: each finished workout as a strength-training session (its name, start and end time) and an estimate of the calories it burned, worked out from the workout's length and your logged bodyweight.\n\n" +
                "Lift Log doesn't read anything from Health Connect, and nothing is sent anywhere else: your workouts stay on your phone. " +
                "You can remove Lift Log's access, or its data, any time in Health Connect's settings."
        }
        setContentView(ScrollView(this).apply { addView(text) })
    }
}
