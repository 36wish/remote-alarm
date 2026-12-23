package com.remotealarm

import android.os.Bundle
import android.text.format.DateFormat
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.TimePicker
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import java.time.DayOfWeek
import java.time.LocalTime
import java.time.format.TextStyle
import java.util.Locale

/** Add a new alarm, or edit one when EXTRA_ID is given. */
class EditAlarmActivity : AppCompatActivity() {
    companion object {
        const val EXTRA_ID = "id"
    }

    private var existing: Alarm? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_edit)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        existing = intent.getStringExtra(EXTRA_ID)?.let { AlarmStore.get(this, it) }
        title = getString(if (existing == null) R.string.new_alarm else R.string.edit_alarm)

        val picker = findViewById<TimePicker>(R.id.time_picker)
        val label = findViewById<EditText>(R.id.label)
        val chips = findViewById<ChipGroup>(R.id.days)
        picker.setIs24HourView(DateFormat.is24HourFormat(this))

        val start = existing?.let { LocalTime.of(it.hour, it.minute) } ?: LocalTime.of(7, 0)
        picker.hour = start.hour
        picker.minute = start.minute
        label.setText(existing?.label ?: "")

        for (d in 1..7) {
            chips.addView(Chip(this).apply {
                id = 1000 + d
                text = DayOfWeek.of(d).getDisplayName(TextStyle.SHORT, Locale.getDefault())
                isCheckable = true
                isChecked = existing?.days?.contains(d) == true
            })
        }

        findViewById<Button>(R.id.save).setOnClickListener {
            val days = (1..7).filter { chips.findViewById<Chip>(1000 + it).isChecked }
            save(picker.hour, picker.minute, days, label.text.toString().trim())
        }
        findViewById<Button>(R.id.delete).apply {
            visibility = if (existing != null) View.VISIBLE else View.GONE
            setOnClickListener {
                existing?.let {
                    AlarmStore.delete(this@EditAlarmActivity, it.id)
                    done()
                }
            }
        }
    }

    private fun save(hour: Int, minute: Int, days: List<Int>, label: String) {
        val base = existing
        val date = if (days.isEmpty()) AlarmSchedule.nextDateFor(hour, minute) else null
        val alarm = base?.copy(
            hour = hour, minute = minute, days = days, date = date, label = label, enabled = true,
            updatedAt = AlarmStore.bump(base.updatedAt),
        ) ?: Alarm(hour = hour, minute = minute, days = days, date = date, label = label)
        if (AlarmStore.snooze(this)?.first == alarm.id) AlarmStore.setSnooze(this, null, 0)
        AlarmStore.upsert(this, alarm)
        done()
    }

    private fun done() {
        AlarmScheduler.reschedule(this)
        SyncScheduler.syncNow(this)
        finish()
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }
}
