package com.remotealarm

import android.os.Bundle
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import kotlin.concurrent.thread

/** Server address and token for remote control, plus snooze length. */
class SettingsActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        setTitle(R.string.settings)

        val url = findViewById<EditText>(R.id.server_url)
        val token = findViewById<EditText>(R.id.token)
        val snooze = findViewById<EditText>(R.id.snooze_minutes)
        val result = findViewById<TextView>(R.id.test_result)

        url.setText(AlarmStore.serverUrl(this))
        token.setText(AlarmStore.token(this))
        snooze.setText(AlarmStore.snoozeMinutes(this).toString())

        findViewById<Button>(R.id.save_settings).setOnClickListener {
            persist(url.text.toString(), token.text.toString(), snooze.text.toString())
            SyncScheduler.syncNow(this)
            finish()
        }

        findViewById<Button>(R.id.test_connection).setOnClickListener {
            persist(url.text.toString(), token.text.toString(), snooze.text.toString())
            result.setText(R.string.testing)
            val app = applicationContext
            thread {
                val message = try {
                    val client = ApiClient(AlarmStore.serverUrl(app), AlarmStore.token(app))
                    val health = client.health()
                    val storage = health.optString("storage")
                    if (storage == "none") {
                        getString(R.string.test_no_storage)
                    } else {
                        val merged = client.sync(AlarmStore.allIncludingDeleted(app))
                        AlarmStore.mergeFromServer(app, merged)
                        AlarmStore.recordSync(app, null)
                        AlarmScheduler.reschedule(app)
                        getString(R.string.test_ok, merged.count { !it.deleted })
                    }
                } catch (e: ApiClient.HttpException) {
                    if (e.code == 401) getString(R.string.test_bad_token) else getString(R.string.test_failed, e.message)
                } catch (e: Exception) {
                    getString(R.string.test_failed, e.message ?: e.javaClass.simpleName)
                }
                runOnUiThread { result.text = message }
            }
        }
    }

    private fun persist(url: String, token: String, snooze: String) {
        AlarmStore.saveServer(this, url, token)
        snooze.toIntOrNull()?.let { AlarmStore.setSnoozeMinutes(this, it) }
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }
}
