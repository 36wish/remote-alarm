package com.remotealarm

import android.content.ActivityNotFoundException
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.progressindicator.LinearProgressIndicator
import java.io.File
import kotlin.concurrent.thread

/** Server address and token for remote control, snooze length, and checking for app updates. */
class SettingsActivity : AppCompatActivity() {
    private lateinit var updateStatus: TextView
    private lateinit var updateProgress: LinearProgressIndicator
    private lateinit var updateAction: Button
    private lateinit var checkUpdate: Button
    /** The APK we've already opened the installer for, so it opens once by itself. */
    private var installerOpenedFor: File? = null
    private val onUpdate: (Updater.State) -> Unit = { render(it, auto = true) }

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
        setUpUpdates()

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

    // ---- updates ----

    private fun setUpUpdates() {
        updateStatus = findViewById(R.id.update_status)
        updateProgress = findViewById(R.id.update_progress)
        updateAction = findViewById(R.id.update_action)
        checkUpdate = findViewById(R.id.check_update)
        findViewById<TextView>(R.id.installed_version).text =
            getString(R.string.installed_version, Updater.installedVersion(this))
        checkUpdate.setOnClickListener { Updater.check(this) }
    }

    override fun onStart() {
        super.onStart()
        Updater.addListener(onUpdate)
        render(Updater.state, auto = false)
    }

    override fun onResume() {
        super.onResume()
        // Back from the "install unknown apps" setting: carry on if it's now allowed.
        Updater.recheckPermission(this)
    }

    override fun onStop() {
        Updater.removeListener(onUpdate)
        super.onStop()
    }

    private fun render(state: Updater.State, auto: Boolean) {
        val busy = state is Updater.State.Checking || state is Updater.State.Downloading
        checkUpdate.isEnabled = !busy
        updateProgress.visibility = if (busy) View.VISIBLE else View.GONE
        updateAction.visibility = View.GONE
        updateAction.setOnClickListener(null)
        updateStatus.visibility = if (state is Updater.State.Idle) View.GONE else View.VISIBLE

        fun action(text: String, onClick: () -> Unit) {
            updateAction.text = text
            updateAction.visibility = View.VISIBLE
            updateAction.setOnClickListener { onClick() }
        }

        when (state) {
            Updater.State.Idle -> Unit
            Updater.State.Checking -> {
                updateStatus.setText(R.string.checking_update)
                updateProgress.isIndeterminate = true
            }
            is Updater.State.UpToDate -> updateStatus.setText(R.string.up_to_date)
            is Updater.State.Available -> {
                updateStatus.text = getString(R.string.update_available, state.release.version)
                action(getString(R.string.download_install, state.release.version)) { Updater.download(this, state.release) }
            }
            is Updater.State.Downloading -> {
                val p = state.percent
                updateStatus.text = if (p == null) getString(R.string.downloading, state.release.version)
                else getString(R.string.downloading_percent, state.release.version, p)
                if (p == null) {
                    updateProgress.isIndeterminate = true
                } else {
                    if (updateProgress.isIndeterminate) {
                        // The indicator must be hidden to switch out of indeterminate mode.
                        updateProgress.visibility = View.INVISIBLE
                        updateProgress.isIndeterminate = false
                        updateProgress.visibility = View.VISIBLE
                    }
                    updateProgress.setProgressCompat(p, true)
                }
            }
            is Updater.State.NeedsPermission -> {
                updateStatus.setText(R.string.update_needs_permission)
                action(getString(R.string.allow_installs)) {
                    runCatching { startActivity(Updater.unknownSourcesSettingsIntent(this)) }
                }
            }
            is Updater.State.ReadyToInstall -> {
                updateStatus.text = getString(R.string.update_ready, state.release.version)
                action(getString(R.string.install, state.release.version)) { openInstaller(state.apk) }
                if (auto && installerOpenedFor != state.apk) openInstaller(state.apk)
            }
            is Updater.State.Failed -> {
                updateStatus.text = state.message
                val release = state.release
                if (release != null) action(getString(R.string.try_again)) { Updater.download(this, release) }
            }
        }
    }

    private fun openInstaller(apk: File) {
        installerOpenedFor = apk
        try {
            startActivity(Updater.installIntent(this, apk))
        } catch (e: ActivityNotFoundException) {
            updateStatus.setText(R.string.update_error_generic)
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
