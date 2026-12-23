package com.remotealarm

import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.TimeZone

/** Talks to the Vercel API. Blocking: call from a background thread (SyncWorker does). */
class ApiClient(private val baseUrl: String, private val token: String) {

    class HttpException(val code: Int, message: String) : IOException(message)

    /** POST /api/sync: sends every local alarm (tombstones too) and gets the merged list back. */
    fun sync(alarms: List<Alarm>): List<Alarm> {
        val body = JSONObject()
            .put("alarms", Alarm.listToJson(alarms))
            .put("timeZone", TimeZone.getDefault().id)
        val res = request("POST", "/api/sync", body)
        return Alarm.listFromJson(res.getJSONArray("alarms"))
    }

    /** GET /api/health: checks the address without needing the token. */
    fun health(): JSONObject = request("GET", "/api/health", null)

    private fun request(method: String, path: String, body: JSONObject?): JSONObject {
        val conn = (URL(baseUrl.trimEnd('/') + path).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 15_000
            readTimeout = 20_000
            setRequestProperty("Accept", "application/json")
            setRequestProperty("Authorization", "Bearer $token")
            if (body != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
            }
        }
        try {
            if (body != null) conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() } ?: ""
            if (code !in 200..299) {
                val msg = runCatching { JSONObject(text).getString("error") }.getOrDefault("HTTP $code")
                throw HttpException(code, msg)
            }
            return JSONObject(text)
        } finally {
            conn.disconnect()
        }
    }
}
