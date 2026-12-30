package com.remotealarm

import android.graphics.Rect
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.text.format.DateFormat
import android.util.TypedValue
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.Space
import android.widget.TextView
import android.widget.ToggleButton
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.content.res.AppCompatResources
import androidx.appcompat.widget.AppCompatToggleButton
import java.time.DayOfWeek
import java.time.LocalTime
import java.text.DateFormatSymbols
import java.time.format.TextStyle
import java.util.Locale

/** Add a new alarm, or edit one when EXTRA_ID is given. Save and delete are in the top bar. */
class EditAlarmActivity : AppCompatActivity() {
    companion object {
        const val EXTRA_ID = "id"
        private const val STATE_HOUR = "hour"
        private const val STATE_MINUTE = "minute"
        private const val STATE_FACE = "face"
        private const val STATE_TYPING = "typing"
    }

    private var existing: Alarm? = null
    private lateinit var dayButtons: Map<Int, ToggleButton>
    private lateinit var label: EditText
    private lateinit var hourBox: EditText
    private lateinit var minuteBox: EditText
    private lateinit var am: TextView
    private lateinit var pm: TextView
    private lateinit var clock: ClockFaceView
    private lateinit var inputMode: ImageButton

    private var is24Hour = false
    /** 0-23 */
    private var hour = 7
    private var minute = 0
    private var face = ClockFaceView.Mode.HOUR
    /** True while the time is typed with the keyboard instead of picked on the clock. */
    private var typing = false
    private var updatingBoxes = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_edit)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        existing = intent.getStringExtra(EXTRA_ID)?.let { AlarmStore.get(this, it) }
        title = getString(if (existing == null) R.string.new_alarm else R.string.edit_alarm)

        label = findViewById(R.id.label)
        hourBox = findViewById(R.id.hour_box)
        minuteBox = findViewById(R.id.minute_box)
        am = findViewById(R.id.am)
        pm = findViewById(R.id.pm)
        clock = findViewById(R.id.clock)
        inputMode = findViewById(R.id.input_mode)
        is24Hour = DateFormat.is24HourFormat(this)

        val start = existing?.let { LocalTime.of(it.hour, it.minute) } ?: LocalTime.of(7, 0)
        hour = savedInstanceState?.getInt(STATE_HOUR) ?: start.hour
        minute = savedInstanceState?.getInt(STATE_MINUTE) ?: start.minute
        face = savedInstanceState?.getString(STATE_FACE)?.let { ClockFaceView.Mode.valueOf(it) } ?: ClockFaceView.Mode.HOUR
        typing = savedInstanceState?.getBoolean(STATE_TYPING) ?: false
        if (savedInstanceState == null) label.setText(existing?.label ?: "")

        setUpTimePicker()
        dayButtons = addDayButtons(findViewById(R.id.days))
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        readTypedTime()
        outState.putInt(STATE_HOUR, hour)
        outState.putInt(STATE_MINUTE, minute)
        outState.putString(STATE_FACE, face.name)
        outState.putBoolean(STATE_TYPING, typing)
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.edit, menu)
        menu.findItem(R.id.action_delete).isVisible = existing != null
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean = when (item.itemId) {
        R.id.action_save -> { trySave(); true }
        R.id.action_delete -> {
            existing?.let {
                AlarmStore.delete(this, it.id)
                done()
            }
            true
        }
        else -> super.onOptionsItemSelected(item)
    }

    // ---- time picker ----

    private fun setUpTimePicker() {
        // Always capitals: some languages (for example New Zealand English) give "am" and "pm".
        val locale = Locale.getDefault()
        val symbols = DateFormatSymbols.getInstance(locale).amPmStrings
        am.text = symbols[0].uppercase(locale)
        pm.text = symbols[1].uppercase(locale)
        findViewById<View>(R.id.am_pm).visibility = if (is24Hour) View.GONE else View.VISIBLE
        fitTimeRow()
        am.setOnClickListener { setPm(false) }
        pm.setOnClickListener { setPm(true) }

        clock.is24Hour = is24Hour
        clock.listener = ClockFaceView.Listener { mode, value, finished ->
            if (mode == ClockFaceView.Mode.HOUR) hour = value else minute = value
            // Like Android's own picker: once an hour is chosen, move on to the minutes.
            if (mode == ClockFaceView.Mode.HOUR && finished) face = ClockFaceView.Mode.MINUTE
            render()
        }

        hourBox.setOnClickListener { if (!typing) { face = ClockFaceView.Mode.HOUR; render() } }
        minuteBox.setOnClickListener { if (!typing) { face = ClockFaceView.Mode.MINUTE; render() } }
        hourBox.setOnFocusChangeListener { _, has -> if (has && typing) { face = ClockFaceView.Mode.HOUR; renderBoxColors() } }
        minuteBox.setOnFocusChangeListener { _, has -> if (has && typing) { face = ClockFaceView.Mode.MINUTE; renderBoxColors() } }
        val watcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (!updatingBoxes && typing) {
                    hourBox.error = null
                    minuteBox.error = null
                }
            }
        }
        hourBox.addTextChangedListener(watcher)
        minuteBox.addTextChangedListener(watcher)

        inputMode.setOnClickListener {
            if (typing) {
                if (!readTypedTime()) return@setOnClickListener
                typing = false
                hideKeyboard()
            } else {
                typing = true
                face = ClockFaceView.Mode.HOUR
            }
            render()
            if (typing) {
                hourBox.requestFocus()
                hourBox.selectAll()
                getSystemService(InputMethodManager::class.java)?.showSoftInput(hourBox, InputMethodManager.SHOW_IMPLICIT)
            }
        }
        render()
    }

    /**
     * The colon stays in the middle, so each half of the row gets half the width. On a phone too narrow for
     * a box plus AM/PM in one half, both boxes shrink by the same amount so the colon stays centred.
     */
    private fun fitTimeRow() {
        val density = resources.displayMetrics.density
        sizeDigits(96 * density)
        findViewById<View>(R.id.time_right).addOnLayoutChangeListener { v, l, _, r, _, ol, _, or, _ ->
            if (r - l == or - ol) return@addOnLayoutChangeListener
            val amPmWidth = if (is24Hour) 0f else (12 + 48) * density
            val boxWidth = minOf(96 * density, (r - l) - amPmWidth).toInt().coerceAtLeast((56 * density).toInt())
            var changed = false
            for (box in listOf(hourBox, minuteBox)) {
                if (box.layoutParams.width != boxWidth) {
                    box.layoutParams = box.layoutParams.apply { width = boxWidth }
                    changed = true
                }
            }
            if (changed) {
                sizeDigits(boxWidth.toFloat())
                v.post { v.requestLayout() }
            }
        }
        // Keep the colon's dots on the middle of the digits whenever the boxes are laid out.
        findViewById<View>(R.id.time_row).addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> placeColon() }
    }

    /**
     * The digits are 60sp, but never bigger than fits the box: with a large font size the box doesn't grow,
     * so the text would be cut off.
     */
    private fun sizeDigits(boxWidthPx: Float) {
        val metrics = resources.displayMetrics
        val sp60 = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 60f, metrics)
        val fit = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 60f, metrics) * (boxWidthPx / (96 * metrics.density))
        val size = minOf(sp60, fit)
        for (box in listOf(hourBox, minuteBox)) box.setTextSize(TypedValue.COMPLEX_UNIT_PX, size)
        placeColon()
    }

    /** Middle of a digit (from its baseline up to the top of the digit), in hourBox's coordinates. */
    private fun digitMiddleInBox(): Pair<Float, Float> {
        val bounds = Rect()
        hourBox.paint.getTextBounds("0123456789", 0, 10, bounds)
        val baseline = hourBox.baseline.toFloat()
        return (baseline + (bounds.top + bounds.bottom) / 2f) to (bounds.bottom - bounds.top).toFloat()
    }

    private fun placeColon() {
        val colon = findViewById<ColonView>(R.id.time_colon)
        if (hourBox.height == 0 || hourBox.layout == null) return
        val (middle, height) = digitMiddleInBox()
        val boxLoc = IntArray(2)
        val colonLoc = IntArray(2)
        hourBox.getLocationInWindow(boxLoc)
        colon.getLocationInWindow(colonLoc)
        colon.digitHeight = height
        colon.centerY = boxLoc[1] - colonLoc[1] + middle
    }

    private fun setPm(on: Boolean) {
        if (typing) readTypedTime()
        if (on && hour < 12) hour += 12
        if (!on && hour >= 12) hour -= 12
        render()
    }

    /** The hour as shown in the box: 1-12 on 12-hour phones, 00-23 on 24-hour phones. */
    private fun displayHour(): String =
        if (is24Hour) "%02d".format(hour) else (if (hour % 12 == 0) 12 else hour % 12).toString()

    private fun render() {
        updatingBoxes = true
        for ((box, text) in listOf(hourBox to displayHour(), minuteBox to "%02d".format(minute))) {
            box.isFocusable = typing
            box.isFocusableInTouchMode = typing
            box.isCursorVisible = typing
            if (box.text.toString() != text && !(typing && box.hasFocus())) box.setText(text)
        }
        updatingBoxes = false
        renderBoxColors()

        val isPm = hour >= 12
        am.setTextColor(getColor(if (isPm) R.color.am_pm_off else R.color.am_pm_on))
        pm.setTextColor(getColor(if (isPm) R.color.am_pm_on else R.color.am_pm_off))
        am.isSelected = !isPm
        pm.isSelected = isPm

        clock.visibility = if (typing) View.GONE else View.VISIBLE
        clock.hour = hour
        clock.minute = minute
        clock.mode = face
        inputMode.setImageResource(if (typing) R.drawable.ic_clock else R.drawable.ic_keyboard)
        inputMode.contentDescription = getString(if (typing) R.string.use_clock else R.string.type_time)
    }

    private fun renderBoxColors() {
        val hourOn = face == ClockFaceView.Mode.HOUR
        hourBox.setTextColor(getColor(if (hourOn) R.color.time_box_text else R.color.time_box_text_off))
        minuteBox.setTextColor(getColor(if (hourOn) R.color.time_box_text_off else R.color.time_box_text))
        hourBox.isSelected = hourOn
        minuteBox.isSelected = !hourOn
    }

    /** Reads the typed hour and minute. Shows an error and returns false if either isn't a valid time. */
    private fun readTypedTime(): Boolean {
        if (!typing) return true
        val h = hourBox.text.toString().trim().toIntOrNull()
        val m = minuteBox.text.toString().trim().toIntOrNull()
        val hourOk = h != null && if (is24Hour) h in 0..23 else h in 1..12
        if (!hourOk) {
            hourBox.error = if (is24Hour) getString(R.string.invalid_hour, 0, 23) else getString(R.string.invalid_hour, 1, 12)
            hourBox.requestFocus()
            return false
        }
        if (m == null || m !in 0..59) {
            minuteBox.error = getString(R.string.invalid_minute)
            minuteBox.requestFocus()
            return false
        }
        hour = if (is24Hour) h!! else (h!! % 12) + if (hour >= 12) 12 else 0
        minute = m
        return true
    }

    private fun hideKeyboard() {
        currentFocus?.let { getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(it.windowToken, 0) }
        currentFocus?.clearFocus()
    }

    private fun trySave() {
        if (!readTypedTime()) return
        val days = (1..7).filter { dayButtons.getValue(it).isChecked }
        save(hour, minute, days, label.text.toString().trim())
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
