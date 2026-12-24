package com.remotealarm

import android.os.Bundle
import android.text.format.DateFormat
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Space
import android.widget.TimePicker
import android.widget.ToggleButton
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.content.res.AppCompatResources
import androidx.appcompat.widget.AppCompatToggleButton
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
        picker.setIs24HourView(DateFormat.is24HourFormat(this))

        val start = existing?.let { LocalTime.of(it.hour, it.minute) } ?: LocalTime.of(7, 0)
        picker.hour = start.hour
        picker.minute = start.minute
        label.setText(existing?.label ?: "")

        val dayButtons = addDayButtons(findViewById(R.id.days))

        findViewById<Button>(R.id.save).setOnClickListener {
            val days = (1..7).filter { dayButtons.getValue(it).isChecked }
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

    /** One round button per day, Sunday first. Returns them by ISO day number (1 = Monday, 7 = Sunday). */
    private fun addDayButtons(row: LinearLayout): Map<Int, ToggleButton> {
        val metrics = resources.displayMetrics
        // 44dp, or smaller when seven of them wouldn't fit between the 20dp margins.
        val size = minOf(44 * metrics.density, (metrics.widthPixels - 40 * metrics.density) / 7).toInt()
        return listOf(7, 1, 2, 3, 4, 5, 6).associateWith { d ->
            if (row.childCount > 0) row.addView(Space(this), LinearLayout.LayoutParams(0, 0, 1f))
            val day = DayOfWeek.of(d)
            val button = AppCompatToggleButton(this).apply {
                id = 1000 + d
                textOn = day.getDisplayName(TextStyle.NARROW_STANDALONE, Locale.getDefault())
                textOff = textOn
                contentDescription = day.getDisplayName(TextStyle.FULL, Locale.getDefault())
                setBackgroundResource(R.drawable.day_background)
                setTextColor(AppCompatResources.getColorStateList(context, R.color.day_text))
                textSize = 16f
                minWidth = 0
                minHeight = 0
                minimumWidth = 0
                minimumHeight = 0
                setPadding(0, 0, 0, 0)
                stateListAnimator = null
                isChecked = existing?.days?.contains(d) == true
            }
            row.addView(button, LinearLayout.LayoutParams(size, size))
            button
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
