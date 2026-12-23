package com.remotealarm

import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import android.widget.Button
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

/** Full-screen alarm shown over the lock screen while the alarm rings. */
class RingActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON,
            )
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_ring)

        val alarm = AlarmService.ringingAlarmId?.let { AlarmStore.get(this, it) }
        findViewById<TextView>(R.id.ring_time).text =
            alarm?.let { AlarmSchedule.formatTime(this, it.hour, it.minute) } ?: getString(R.string.app_name)
        findViewById<TextView>(R.id.ring_label).text = alarm?.label?.ifBlank { null } ?: getString(R.string.alarm_ringing)

        findViewById<Button>(R.id.snooze).apply {
            text = getString(R.string.snooze_for, AlarmStore.snoozeMinutes(this@RingActivity))
            setOnClickListener { AlarmService.snooze(this@RingActivity); finish() }
        }
        findViewById<Button>(R.id.dismiss).setOnClickListener { AlarmService.dismiss(this); finish() }
    }

    override fun onStart() {
        super.onStart()
        if (AlarmService.ringingAlarmId == null) finish()
        AlarmService.onStopped = { runOnUiThread { finish() } }
    }

    override fun onStop() {
        AlarmService.onStopped = null
        super.onStop()
    }
}
