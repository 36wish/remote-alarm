package com.remotealarm

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * One alarm. Same shape as the server's (see vercel/lib/types.ts).
 * days: ISO weekdays, 1 = Monday ... 7 = Sunday. Empty = one-off alarm on [date] (yyyy-MM-dd).
 * updatedAt decides which copy wins in a sync; deleted is a tombstone so deletes reach the server.
 */
data class Alarm(
    val id: String = UUID.randomUUID().toString(),
    val hour: Int,
    val minute: Int,
    val days: List<Int> = emptyList(),
    val date: String? = null,
    val enabled: Boolean = true,
    val label: String = "",
    val updatedAt: Long = System.currentTimeMillis(),
    val deleted: Boolean = false,
) {
    val isRepeating: Boolean get() = days.isNotEmpty()

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("hour", hour)
        put("minute", minute)
        put("days", JSONArray(days))
        put("date", date ?: JSONObject.NULL)
        put("enabled", enabled)
        put("label", label)
        put("updatedAt", updatedAt)
        put("deleted", deleted)
    }

    companion object {
        fun fromJson(o: JSONObject): Alarm {
            val daysJson = o.optJSONArray("days") ?: JSONArray()
            val days = (0 until daysJson.length()).map { daysJson.getInt(it) }.filter { it in 1..7 }.distinct().sorted()
            return Alarm(
                id = o.getString("id"),
                hour = o.getInt("hour").coerceIn(0, 23),
                minute = o.getInt("minute").coerceIn(0, 59),
                days = days,
                date = if (o.isNull("date")) null else o.optString("date").ifBlank { null },
                enabled = o.optBoolean("enabled", true),
                label = o.optString("label", ""),
                updatedAt = o.optLong("updatedAt", 0L),
                deleted = o.optBoolean("deleted", false),
            )
        }

        fun listFromJson(a: JSONArray): List<Alarm> =
            (0 until a.length()).mapNotNull { i -> runCatching { fromJson(a.getJSONObject(i)) }.getOrNull() }

        fun listToJson(list: List<Alarm>): JSONArray = JSONArray().apply { list.forEach { put(it.toJson()) } }

        /** Newest edit wins; on a tie a delete wins. Same rule as the server. */
        fun newer(a: Alarm, b: Alarm): Alarm = when {
            a.updatedAt != b.updatedAt -> if (a.updatedAt > b.updatedAt) a else b
            a.deleted -> a
            else -> b
        }
    }
}
