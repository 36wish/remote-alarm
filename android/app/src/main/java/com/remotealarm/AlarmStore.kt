package com.remotealarm

import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CopyOnWriteArraySet

/** Alarms and settings, kept in SharedPreferences. Small enough that a database isn't needed. */
object AlarmStore {
    private const val PREFS = "remote_alarm"
    private const val KEY_ALARMS = "alarms"
    private const val TOMBSTONE_TTL_MS = 30L * 24 * 60 * 60 * 1000

    private val lock = Any()
    private val listeners = CopyOnWriteArraySet<() -> Unit>()
    private val main = Handler(Looper.getMainLooper())

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Called on the main thread whenever alarms change (locally or by a sync). */
    fun addListener(l: () -> Unit) { listeners += l }
    fun removeListener(l: () -> Unit) { listeners -= l }
    fun notifyChanged() = main.post { listeners.forEach { it() } }

    // ---- alarms ----

    fun allIncludingDeleted(context: Context): List<Alarm> = synchronized(lock) {
        val raw = prefs(context).getString(KEY_ALARMS, null) ?: return emptyList()
        runCatching { Alarm.listFromJson(JSONArray(raw)) }.getOrDefault(emptyList())
    }

    fun all(context: Context): List<Alarm> =
        allIncludingDeleted(context).filter { !it.deleted }.sortedBy { it.hour * 60 + it.minute }

    fun get(context: Context, id: String): Alarm? = all(context).firstOrNull { it.id == id }

    private fun write(context: Context, list: List<Alarm>) {
        val now = System.currentTimeMillis()
        val kept = list.filter { !(it.deleted && now - it.updatedAt > TOMBSTONE_TTL_MS) }
        prefs(context).edit().putString(KEY_ALARMS, Alarm.listToJson(kept).toString()).apply()
    }

    fun upsert(context: Context, alarm: Alarm) {
        synchronized(lock) {
            val list = allIncludingDeleted(context).filter { it.id != alarm.id } + alarm
            write(context, list)
        }
        notifyChanged()
    }

    fun delete(context: Context, id: String) {
        synchronized(lock) {
            val list = allIncludingDeleted(context).map {
                if (it.id == id) it.copy(deleted = true, enabled = false, updatedAt = bump(it.updatedAt)) else it
            }
            write(context, list)
        }
        notifyChanged()
    }

    /** Merges alarms that came back from the server with whatever is stored now (newest edit wins). */
    fun mergeFromServer(context: Context, server: List<Alarm>) {
        synchronized(lock) {
            val merged = allIncludingDeleted(context).associateBy { it.id }.toMutableMap()
            for (s in server) {
                val local = merged[s.id]
                merged[s.id] = if (local == null) s else Alarm.newer(local, s)
            }
            write(context, merged.values.toList())
        }
        notifyChanged()
    }

    /** A timestamp for an edit that is always later than the previous edit, even if the clock is behind. */
    fun bump(previous: Long): Long = maxOf(System.currentTimeMillis(), previous + 1)

    // ---- settings ----

    fun serverUrl(context: Context): String = prefs(context).getString("serverUrl", "") ?: ""
    fun token(context: Context): String = prefs(context).getString("token", "") ?: ""
    fun isRemoteConfigured(context: Context) = serverUrl(context).isNotBlank() && token(context).isNotBlank()

    fun saveServer(context: Context, url: String, token: String) {
        prefs(context).edit()
            .putString("serverUrl", url.trim().trimEnd('/'))
            .putString("token", token.trim())
            .apply()
    }

    fun snoozeMinutes(context: Context): Int = prefs(context).getInt("snoozeMinutes", 10)
    fun setSnoozeMinutes(context: Context, minutes: Int) =
        prefs(context).edit().putInt("snoozeMinutes", minutes.coerceIn(1, 60)).apply()

    /** A pending snooze: the alarm id and when it rings again, or null. */
    fun snooze(context: Context): Pair<String, Long>? {
        val p = prefs(context)
        val id = p.getString("snoozeId", null) ?: return null
        val at = p.getLong("snoozeAt", 0L)
        return if (at > System.currentTimeMillis()) id to at else null
    }

    fun setSnooze(context: Context, id: String?, at: Long) {
        prefs(context).edit().apply {
            if (id == null) remove("snoozeId").remove("snoozeAt") else putString("snoozeId", id).putLong("snoozeAt", at)
        }.apply()
        notifyChanged()
    }

    // ---- upcoming alarms ----

    /**
     * Rings of repeating alarms that were dismissed early: alarm id to the time (epoch ms) to skip.
     * Kept on the phone only. Any later edit to the alarm changes its updatedAt, which cancels the skip.
     */
    fun skips(context: Context): Map<String, Long> {
        val saved = readObject(context, "skips")
        return all(context).mapNotNull { a ->
            saved.optJSONObject(a.id)?.takeIf { it.optLong("updatedAt") == a.updatedAt }?.let { a.id to it.optLong("at") }
        }.toMap()
    }

    fun skip(context: Context, alarm: Alarm, at: Long) {
        synchronized(lock) {
            val saved = readObject(context, "skips")
            saved.keys().asSequence().toList()
                .filter { (saved.optJSONObject(it)?.optLong("at") ?: 0L) < System.currentTimeMillis() }
                .forEach { saved.remove(it) }
            saved.put(alarm.id, JSONObject().put("at", at).put("updatedAt", alarm.updatedAt))
            prefs(context).edit().putString("skips", saved.toString()).apply()
        }
        notifyChanged()
    }

    /** Which upcoming rings have already had their notification: alarm id to a key for that ring. */
    fun announced(context: Context): Map<String, String> =
        readObject(context, "announced").let { o -> o.keys().asSequence().associateWith { o.optString(it) } }

    fun setAnnounced(context: Context, keys: Map<String, String>) =
        prefs(context).edit().putString("announced", JSONObject(keys).toString()).apply()

    private fun readObject(context: Context, key: String): JSONObject =
        prefs(context).getString(key, null)?.let { runCatching { JSONObject(it) }.getOrNull() } ?: JSONObject()

    // ---- sync status ----

    fun lastSync(context: Context): Long = prefs(context).getLong("lastSync", 0L)
    fun lastSyncError(context: Context): String? = prefs(context).getString("lastSyncError", null)

    fun recordSync(context: Context, error: String?) {
        prefs(context).edit().apply {
            if (error == null) putLong("lastSync", System.currentTimeMillis()).remove("lastSyncError")
            else putString("lastSyncError", error)
        }.apply()
        notifyChanged()
    }
}
