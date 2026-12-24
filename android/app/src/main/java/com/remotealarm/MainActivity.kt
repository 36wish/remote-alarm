package com.remotealarm

import android.content.Intent
import android.os.Bundle
import android.text.format.DateUtils
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.floatingactionbutton.FloatingActionButton
import com.google.android.material.materialswitch.MaterialSwitch

class MainActivity : AppCompatActivity() {
    private lateinit var adapter: AlarmAdapter
    private lateinit var header: TextView
    private lateinit var syncStatus: TextView
    private lateinit var empty: TextView
    private val onChange: () -> Unit = { refresh() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        header = findViewById(R.id.next_alarm)
        syncStatus = findViewById(R.id.sync_status)
        empty = findViewById(R.id.empty)

        adapter = AlarmAdapter(
            onClick = { startActivity(Intent(this, EditAlarmActivity::class.java).putExtra(EditAlarmActivity.EXTRA_ID, it.id)) },
            onToggle = { alarm, on -> setEnabled(alarm, on) },
            onLongClick = { confirmDelete(it) },
        )
        findViewById<RecyclerView>(R.id.list).apply {
            layoutManager = LinearLayoutManager(this@MainActivity)
            adapter = this@MainActivity.adapter
        }
        findViewById<FloatingActionButton>(R.id.add).setOnClickListener {
            startActivity(Intent(this, EditAlarmActivity::class.java))
        }
        AlarmScheduler.reschedule(this)
    }

    override fun onStart() {
        super.onStart()
        AlarmStore.addListener(onChange)
        refresh()
        // Opening the app pulls in any remote changes straight away.
        SyncScheduler.syncNow(this)
    }

    override fun onStop() {
        AlarmStore.removeListener(onChange)
        super.onStop()
    }

    private fun refresh() {
        val alarms = AlarmStore.all(this)
        val snooze = AlarmStore.snooze(this)
        // A one-off alarm is stored as off once it rings, but it isn't finished while it's ringing or snoozed.
        adapter.submit(alarms, setOfNotNull(snooze?.first, AlarmService.ringingAlarmId))
        empty.visibility = if (alarms.isEmpty()) View.VISIBLE else View.GONE

        val next = AlarmSchedule.next(this)
        header.text = when {
            snooze != null -> getString(R.string.snoozed_until, DateUtils.formatDateTime(this, snooze.second, DateUtils.FORMAT_SHOW_TIME))
            next != null -> getString(
                R.string.next_alarm,
                AlarmSchedule.formatTime(this, next.first.hour, next.first.minute),
                AlarmSchedule.describeUntil(this, next.second),
            )
            else -> getString(R.string.no_alarm_set)
        }

        syncStatus.text = when {
            !AlarmStore.isRemoteConfigured(this) -> getString(R.string.remote_off)
            AlarmStore.lastSyncError(this) != null -> getString(R.string.sync_error, AlarmStore.lastSyncError(this))
            AlarmStore.lastSync(this) > 0 -> getString(
                R.string.synced_at,
                DateUtils.getRelativeTimeSpanString(AlarmStore.lastSync(this), System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS),
            )
            else -> getString(R.string.not_synced_yet)
        }
    }

    private fun setEnabled(alarm: Alarm, on: Boolean) {
        var updated = alarm.copy(enabled = on, updatedAt = AlarmStore.bump(alarm.updatedAt))
        // Switching on a one-off alarm whose date has passed moves it to the next matching time.
        if (on && !updated.isRepeating && AlarmSchedule.nextOccurrence(updated) == null) {
            updated = updated.copy(date = AlarmSchedule.nextDateFor(updated.hour, updated.minute))
        }
        if (!on && AlarmStore.snooze(this)?.first == alarm.id) AlarmStore.setSnooze(this, null, 0)
        if (!on && AlarmService.ringingAlarmId == alarm.id) AlarmService.dismiss(this)
        AlarmStore.upsert(this, updated)
        AlarmScheduler.reschedule(this)
        SyncScheduler.syncNow(this)
    }

    private fun confirmDelete(alarm: Alarm) {
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.delete_alarm_q, AlarmSchedule.formatTime(this, alarm.hour, alarm.minute)))
            .setPositiveButton(R.string.delete) { _, _ ->
                AlarmStore.delete(this, alarm.id)
                AlarmScheduler.reschedule(this)
                SyncScheduler.syncNow(this)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.main, menu)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean = when (item.itemId) {
        R.id.action_sync -> { SyncScheduler.syncNow(this); true }
        R.id.action_settings -> { startActivity(Intent(this, SettingsActivity::class.java)); true }
        else -> super.onOptionsItemSelected(item)
    }
}

class AlarmAdapter(
    private val onClick: (Alarm) -> Unit,
    private val onToggle: (Alarm, Boolean) -> Unit,
    private val onLongClick: (Alarm) -> Unit,
) : RecyclerView.Adapter<AlarmAdapter.Holder>() {
    private var items: List<Alarm> = emptyList()

    private var unfinished: Set<String> = emptySet()

    /** [unfinished] holds the ids of alarms that are ringing or snoozed; they show as on. */
    fun submit(list: List<Alarm>, unfinished: Set<String>) {
        items = list
        this.unfinished = unfinished
        notifyDataSetChanged()
    }

    class Holder(view: View) : RecyclerView.ViewHolder(view) {
        val time: TextView = view.findViewById(R.id.time)
        val detail: TextView = view.findViewById(R.id.detail)
        val toggle: MaterialSwitch = view.findViewById(R.id.toggle)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        Holder(LayoutInflater.from(parent.context).inflate(R.layout.item_alarm, parent, false))

    override fun getItemCount() = items.size

    override fun onBindViewHolder(h: Holder, position: Int) {
        val a = items[position]
        val ctx = h.itemView.context
        h.time.text = AlarmSchedule.formatTime(ctx, a.hour, a.minute)
        val on = a.enabled || a.id in unfinished
        h.time.alpha = if (on) 1f else 0.45f
        h.detail.text = listOf(AlarmSchedule.describeDays(ctx, a), a.label).filter { it.isNotBlank() }.joinToString(" · ")
        h.toggle.setOnCheckedChangeListener(null)
        h.toggle.isChecked = on
        h.toggle.setOnCheckedChangeListener { _, checked -> onToggle(a, checked) }
        h.itemView.setOnClickListener { onClick(a) }
        h.itemView.setOnLongClickListener { onLongClick(a); true }
    }
}
