package com.remotealarm

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CopyOnWriteArraySet
import kotlin.concurrent.thread

/**
 * "Check for update" in Settings: reads the newest GitHub release of this app, downloads its APK, checks it
 * really is a newer build of this app signed with the same key, and hands it to Android's installer (which
 * asks the user to confirm). Lives outside the activity so a download carries on through a screen rotation.
 */
object Updater {
    const val RELEASES_URL = "https://api.github.com/repos/36wish/remote-alarm/releases/latest"

    data class Release(val version: String, val apkName: String, val apkUrl: String, val apkSize: Long)

    sealed class State {
        object Idle : State()
        object Checking : State()
        data class UpToDate(val installed: String) : State()
        data class Available(val release: Release) : State()
        /** percent is null while the size isn't known yet. */
        data class Downloading(val release: Release, val percent: Int?) : State()
        /** Downloaded and checked; waiting for "install unknown apps" to be allowed. */
        data class NeedsPermission(val release: Release, val apk: File) : State()
        data class ReadyToInstall(val release: Release, val apk: File) : State()
        data class Failed(val message: String, val release: Release?) : State()
    }

    /** Network access, swappable in tests. */
    interface Source {
        fun latestReleaseJson(): String
        /** Downloads url into file, reporting bytes so far and the total (or -1 if unknown). */
        fun download(url: String, file: File, progress: (Long, Long) -> Unit)
    }

    /** Checks a downloaded APK, swappable in tests. Returns null if it's fine, otherwise the reason. */
    fun interface Verifier {
        fun problem(context: Context, apk: File): String?
    }

    var source: Source = GitHubSource
    /** Runs the network work off the main thread; tests run it straight away. */
    var runAsync: (() -> Unit) -> Unit = { block -> thread(name = "updater") { block() } }
    var verifier: Verifier = Verifier { context, apk -> verify(context, apk) }

    @Volatile var state: State = State.Idle
        private set

    private val listeners = CopyOnWriteArraySet<(State) -> Unit>()
    private val main = Handler(Looper.getMainLooper())

    fun addListener(l: (State) -> Unit) { listeners += l }
    fun removeListener(l: (State) -> Unit) { listeners -= l }

    private fun set(s: State) {
        state = s
        main.post { listeners.forEach { it(s) } }
    }

    /** For tests. */
    fun reset() {
        state = State.Idle
        source = GitHubSource
        verifier = Verifier { context, apk -> verify(context, apk) }
        runAsync = { block -> thread(name = "updater") { block() } }
        shareUri = { context, apk -> FileProvider.getUriForFile(context, "${context.packageName}.updates", apk) }
    }

    /** For tests and screenshots: show a given state. */
    fun show(s: State) = set(s)

    // ---- versions ----

    fun installedVersion(context: Context): String =
        packageInfo(context.packageManager, context.packageName)?.versionName ?: "0"

    /** "v1.0.17" or "1.0.17" → [1, 0, 17]. Compared as numbers, so 1.0.10 is newer than 1.0.9. */
    fun parseVersion(v: String): List<Int> =
        v.trim().removePrefix("v").removePrefix("V").split('.', '-', '+').mapNotNull { it.toIntOrNull() }

    fun isNewer(candidate: String, installed: String): Boolean {
        val a = parseVersion(candidate)
        val b = parseVersion(installed)
        if (a.isEmpty()) return false
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }
            val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }

    /** Picks the release's APK. */
    fun parseRelease(json: String): Release {
        val o = JSONObject(json)
        val tag = o.getString("tag_name")
        val assets = o.optJSONArray("assets") ?: throw IOException("The release has no files.")
        for (i in 0 until assets.length()) {
            val a = assets.getJSONObject(i)
            val name = a.getString("name")
            if (name.endsWith(".apk", ignoreCase = true)) {
                return Release(tag.removePrefix("v"), name, a.getString("browser_download_url"), a.optLong("size", -1))
            }
        }
        throw IOException("The newest release has no APK.")
    }

    // ---- actions ----

    fun check(context: Context) {
        if (state is State.Checking || state is State.Downloading) return
        val app = context.applicationContext
        set(State.Checking)
        runAsync {
            set(
                try {
                    val release = parseRelease(source.latestReleaseJson())
                    val installed = installedVersion(app)
                    if (isNewer(release.version, installed)) State.Available(release) else State.UpToDate(installed)
                } catch (e: GitHubException) {
                    State.Failed(e.message ?: app.getString(R.string.update_error_generic), null)
                } catch (e: IOException) {
                    State.Failed(app.getString(R.string.update_error_network), null)
                } catch (e: Exception) {
                    State.Failed(app.getString(R.string.update_error_generic), null)
                },
            )
        }
    }

    fun download(context: Context, release: Release) {
        if (state is State.Downloading) return
        val app = context.applicationContext
        val dir = File(app.cacheDir, "updates").apply { mkdirs() }
        set(State.Downloading(release, null))
        runAsync download@{
            val apk = File(dir, release.apkName.replace(Regex("[^A-Za-z0-9._-]"), "_"))
            val part = File(dir, apk.name + ".part")
            try {
                dir.listFiles()?.forEach { if (it != apk || !apk.exists()) it.delete() }
                if (!apk.exists()) {
                    var lastPercent = -1
                    source.download(release.apkUrl, part) { done, total ->
                        val size = if (total > 0) total else release.apkSize
                        val percent = if (size > 0) ((done * 100) / size).toInt().coerceIn(0, 100) else null
                        if (percent != lastPercent) {
                            lastPercent = percent ?: -1
                            set(State.Downloading(release, percent))
                        }
                    }
                    if (release.apkSize > 0 && part.length() != release.apkSize) {
                        part.delete()
                        throw IOException("incomplete")
                    }
                    if (!part.renameTo(apk)) throw IOException("rename")
                }
                val problem = verifier.problem(app, apk)
                if (problem != null) {
                    apk.delete()
                    set(State.Failed(problem, release))
                    return@download
                }
                set(if (canInstall(app)) State.ReadyToInstall(release, apk) else State.NeedsPermission(release, apk))
            } catch (e: Exception) {
                part.delete()
                set(State.Failed(app.getString(R.string.update_error_download), release))
            }
        }
    }

    /** Called when returning to the screen, for example from the "install unknown apps" setting. */
    fun recheckPermission(context: Context) {
        val s = state
        if (s is State.NeedsPermission && canInstall(context)) set(State.ReadyToInstall(s.release, s.apk))
        if (s is State.ReadyToInstall && !canInstall(context)) set(State.NeedsPermission(s.release, s.apk))
    }

    fun canInstall(context: Context): Boolean = context.packageManager.canRequestPackageInstalls()

    fun unknownSourcesSettingsIntent(context: Context): Intent =
        Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))

    /** How the APK is shared with the installer; tests swap it (Robolectric's FileProvider keeps stale paths). */
    var shareUri: (Context, File) -> Uri = { context, apk -> FileProvider.getUriForFile(context, "${context.packageName}.updates", apk) }

    /** Opens Android's installer. The user confirms there. */
    fun installIntent(context: Context, apk: File): Intent {
        val uri = shareUri(context, apk)
        return Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    // ---- checks on the downloaded file ----

    /** Same package, newer version, same signing key as the installed app. */
    fun verify(context: Context, apk: File): String? {
        val pm = context.packageManager
        @Suppress("DEPRECATION")
        val archive = pm.getPackageArchiveInfo(apk.path, 0)
            ?: return context.getString(R.string.update_error_not_apk)
        if (archive.packageName != context.packageName) return context.getString(R.string.update_error_other_app)
        val installed = packageInfo(pm, context.packageName) ?: return context.getString(R.string.update_error_generic)
        if (versionCode(archive) <= versionCode(installed)) return context.getString(R.string.update_error_not_newer)
        val downloaded = ApkSignature.certificateSha256(apk) ?: return context.getString(R.string.update_error_signature)
        val mine = installedCertificates(context) ?: return context.getString(R.string.update_error_signature)
        if (downloaded !in mine) return context.getString(R.string.update_error_signature)
        return null
    }

    @Suppress("DEPRECATION")
    private fun versionCode(p: PackageInfo): Long =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) p.longVersionCode else p.versionCode.toLong()

    @Suppress("DEPRECATION")
    private fun packageInfo(pm: PackageManager, name: String): PackageInfo? =
        runCatching { pm.getPackageInfo(name, 0) }.getOrNull()

    /** SHA-256 of the installed app's signing certificates. */
    @Suppress("DEPRECATION")
    fun installedCertificates(context: Context): Set<String>? = runCatching {
        val pm = context.packageManager
        val sigs = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val info = pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES).signingInfo
            if (info.hasMultipleSigners()) info.apkContentsSigners else info.signingCertificateHistory
        } else {
            pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES).signatures
        }
        sigs.map { ApkSignature.sha256(it.toByteArray()) }.toSet()
    }.getOrNull()

    // ---- GitHub ----

    class GitHubException(message: String) : IOException(message)

    object GitHubSource : Source {
        private fun open(url: String): HttpURLConnection =
            (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 30_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "RemoteAlarm-Android")
            }

        override fun latestReleaseJson(): String {
            val c = open(RELEASES_URL)
            c.setRequestProperty("Accept", "application/vnd.github+json")
            try {
                when (val code = c.responseCode) {
                    200 -> return c.inputStream.bufferedReader().use { it.readText() }
                    404 -> throw GitHubException("No release has been published yet.")
                    403, 429 -> throw GitHubException("GitHub is limiting requests. Try again in a while.")
                    else -> throw GitHubException("GitHub answered with error $code.")
                }
            } finally {
                c.disconnect()
            }
        }

        override fun download(url: String, file: File, progress: (Long, Long) -> Unit) {
            val c = open(url)
            try {
                if (c.responseCode != 200) throw IOException("HTTP ${c.responseCode}")
                val total = c.contentLengthLong
                var done = 0L
                c.inputStream.use { input ->
                    file.outputStream().use { out ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            done += n
                            progress(done, total)
                        }
                    }
                }
                if (total > 0 && done != total) throw IOException("incomplete")
            } finally {
                c.disconnect()
            }
        }
    }
}
