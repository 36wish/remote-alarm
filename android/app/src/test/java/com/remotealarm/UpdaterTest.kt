package com.remotealarm

import android.content.Intent
import android.provider.Settings
import android.view.View
import android.widget.Button
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = TestApp::class, qualifiers = "w390dp-h844dp-xxhdpi")
class UpdaterTest {
    private val context get() = ApplicationProvider.getApplicationContext<TestApp>()

    /** A version one build newer than the one installed (CI sets the build number). */
    private fun newer(): String {
        val v = Updater.parseVersion(Updater.installedVersion(context))
        return (v.dropLast(1) + (v.last() + 1)).joinToString(".")
    }

    private fun releaseJson(version: String) = """
        {"tag_name":"v$version","assets":[
          {"name":"notes.txt","browser_download_url":"https://example.test/notes.txt","size":5},
          {"name":"remote-alarm-$version.apk","browser_download_url":"https://example.test/a.apk","size":10}
        ]}
    """.trimIndent()

    private class FakeSource(
        val json: () -> String,
        val bytes: Int = 10,
        val failAfter: Int? = null,
    ) : Updater.Source {
        override fun latestReleaseJson() = json()
        override fun download(url: String, file: File, progress: (Long, Long) -> Unit) {
            file.outputStream().use { out ->
                for (i in 1..bytes) {
                    if (failAfter != null && i > failAfter) throw IOException("connection lost")
                    out.write(i)
                    progress(i.toLong(), bytes.toLong())
                }
            }
        }
    }

    @Before
    fun setUp() {
        // FileProvider keeps its paths in a static cache, which would still point at an earlier test's folders.
        androidx.core.content.FileProvider::class.java.getDeclaredField("sCache").apply { isAccessible = true }
            .let { (it.get(null) as MutableMap<*, *>).clear() }
        Updater.reset()
        Updater.runAsync = { it() }
        Updater.verifier = Updater.Verifier { _, _ -> null }
        File(context.cacheDir, "updates").deleteRecursively()
        shadowOf(context.packageManager).setCanRequestPackageInstalls(true)
    }

    @After
    fun tearDown() = Updater.reset()

    // ---- versions and parsing ----

    @Test
    fun versionsCompareAsNumbers() {
        assertTrue(Updater.isNewer("1.0.10", "1.0.9"))
        assertTrue(Updater.isNewer("v1.0.18", "1.0.17"))
        assertFalse(Updater.isNewer("1.0.17", "1.0.17"))
        assertFalse(Updater.isNewer("1.0.9", "1.0.10"))
        assertTrue(Updater.isNewer("1.1", "1.0.99"))
        assertFalse(Updater.isNewer("garbage", "1.0.1"))
    }

    @Test
    fun picksTheApkFromTheRelease() {
        val r = Updater.parseRelease(releaseJson("1.0.18"))
        assertEquals("1.0.18", r.version)
        assertEquals("remote-alarm-1.0.18.apk", r.apkName)
        assertEquals(10L, r.apkSize)
    }

    @Test(expected = IOException::class)
    fun releaseWithoutAnApkIsAnError() {
        Updater.parseRelease("""{"tag_name":"v1.0.18","assets":[]}""")
    }

    // ---- signature reading ----

    private fun le32(n: Int) = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(n).array()
    private fun le64(n: Long) = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(n).array()
    private fun prefixed(b: ByteArray) = le32(b.size) + b

    /** A minimal file with the same layout as a v2-signed APK. */
    private fun fakeSignedApk(cert: ByteArray): File {
        val signedData = prefixed(ByteArray(0)) + prefixed(prefixed(cert)) + prefixed(ByteArray(0))
        val signer = prefixed(signedData) + prefixed(ByteArray(0)) + prefixed(ByteArray(0))
        val v2 = prefixed(prefixed(signer))
        val pair = le64((4 + v2.size).toLong()) + le32(0x7109871a) + v2
        val blockSize = (pair.size + 24).toLong()
        val block = le64(blockSize) + pair + le64(blockSize) + "APK Sig Block 42".toByteArray()
        val entries = "PK\u0003\u0004fake entries".toByteArray()
        val cdOffset = entries.size + block.size
        val cd = "PK\u0001\u0002fake central directory".toByteArray()
        val eocd = ByteArrayOutputStream().apply {
            write(byteArrayOf(0x50, 0x4b, 5, 6)); write(ByteArray(12)); write(le32(cdOffset)); write(ByteArray(2))
        }.toByteArray()
        return File.createTempFile("fake", ".apk").apply { writeBytes(entries + block + cd + eocd) }
    }

    @Test
    fun readsTheCertificateFromTheSigningBlock() {
        val cert = "a pretend certificate".toByteArray()
        assertEquals(ApkSignature.sha256(cert), ApkSignature.certificateSha256(fakeSignedApk(cert)))
    }

    @Test
    fun unsignedFileHasNoCertificate() {
        val f = File.createTempFile("plain", ".apk").apply { writeText("not an apk") }
        assertNull(ApkSignature.certificateSha256(f))
    }

    @Test
    fun realVerifierRejectsAFileThatIsNotAnApk() {
        val f = File.createTempFile("plain", ".apk").apply { writeText("not an apk") }
        assertEquals(context.getString(R.string.update_error_not_apk), Updater.verify(context, f))
    }

    // ---- the Settings screen ----

    private fun settings() = Robolectric.buildActivity(SettingsActivity::class.java).setup()

    private fun click(a: SettingsActivity, id: Int) {
        a.findViewById<View>(id).performClick()
        ShadowLooper.idleMainLooper()
    }

    private fun status(a: SettingsActivity) = a.findViewById<TextView>(R.id.update_status).text.toString()
    private fun actionButton(a: SettingsActivity) = a.findViewById<Button>(R.id.update_action)

    @Test
    fun showsTheInstalledVersion() {
        val a = settings().get()
        assertEquals(
            context.getString(R.string.installed_version, Updater.installedVersion(context)),
            a.findViewById<TextView>(R.id.installed_version).text.toString(),
        )
    }

    @Test
    fun alreadyUpToDate() {
        Updater.source = FakeSource({ releaseJson(Updater.installedVersion(context)) })
        val a = settings().get()
        click(a, R.id.check_update)
        assertEquals(context.getString(R.string.up_to_date), status(a))
        assertEquals(View.GONE, actionButton(a).visibility)
    }

    @Test
    fun newerVersionDownloadsChecksAndOpensTheInstaller() {
        val v = newer()
        Updater.source = FakeSource({ releaseJson(v) })
        var verified: File? = null
        Updater.verifier = Updater.Verifier { _, apk -> verified = apk; null }
        val a = settings().get()
        click(a, R.id.check_update)
        assertEquals(context.getString(R.string.update_available, v), status(a))
        assertEquals(context.getString(R.string.download_install, v), actionButton(a).text.toString())

        click(a, R.id.update_action)
        assertEquals("remote-alarm-$v.apk", verified?.name)
        val started = shadowOf(a).nextStartedActivity
        assertEquals(Intent.ACTION_VIEW, started.action)
        assertEquals("application/vnd.android.package-archive", started.type)
        assertTrue(started.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        assertEquals(context.getString(R.string.install, v), actionButton(a).text.toString())
    }

    @Test
    fun installsBlockedUntilThePermissionIsAllowed() {
        shadowOf(context.packageManager).setCanRequestPackageInstalls(false)
        Updater.source = FakeSource({ releaseJson(newer()) })
        val controller = settings()
        val a = controller.get()
        click(a, R.id.check_update)
        click(a, R.id.update_action)
        assertEquals(context.getString(R.string.update_needs_permission), status(a))

        click(a, R.id.update_action)
        val settingsIntent = shadowOf(a).nextStartedActivity
        assertEquals(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, settingsIntent.action)
        assertEquals("package:${context.packageName}", settingsIntent.dataString)

        // The user allows it and comes back.
        shadowOf(context.packageManager).setCanRequestPackageInstalls(true)
        controller.pause().resume()
        ShadowLooper.idleMainLooper()
        assertEquals(Intent.ACTION_VIEW, shadowOf(a).nextStartedActivity.action)
    }

    @Test
    fun noConnection() {
        Updater.source = FakeSource({ throw java.net.UnknownHostException("api.github.com") })
        val a = settings().get()
        click(a, R.id.check_update)
        assertEquals(context.getString(R.string.update_error_network), status(a))
    }

    @Test
    fun gitHubErrorIsShown() {
        Updater.source = FakeSource({ throw Updater.GitHubException("GitHub is limiting requests. Try again in a while.") })
        val a = settings().get()
        click(a, R.id.check_update)
        assertEquals("GitHub is limiting requests. Try again in a while.", status(a))
    }

    @Test
    fun downloadThatFailsPartwayCanBeRetried() {
        val v = newer()
        Updater.source = FakeSource({ releaseJson(v) }, failAfter = 4)
        val a = settings().get()
        click(a, R.id.check_update)
        click(a, R.id.update_action)
        assertEquals(context.getString(R.string.update_error_download), status(a))
        assertEquals(context.getString(R.string.try_again), actionButton(a).text.toString())
        assertTrue("no half-downloaded file left behind", File(context.cacheDir, "updates").listFiles().orEmpty().isEmpty())
        assertNull(shadowOf(a).nextStartedActivity)

        Updater.source = FakeSource({ releaseJson(v) })
        click(a, R.id.update_action)
        assertEquals(Intent.ACTION_VIEW, shadowOf(a).nextStartedActivity.action)
    }

    @Test
    fun downloadThatFailsTheChecksIsNotInstalled() {
        Updater.source = FakeSource({ releaseJson(newer()) })
        Updater.verifier = Updater.Verifier { c, _ -> c.getString(R.string.update_error_signature) }
        val a = settings().get()
        click(a, R.id.check_update)
        click(a, R.id.update_action)
        assertEquals(context.getString(R.string.update_error_signature), status(a))
        assertNull(shadowOf(a).nextStartedActivity)
        assertTrue(File(context.cacheDir, "updates").listFiles().orEmpty().isEmpty())
    }

    @Test
    fun showsDownloadProgress() {
        val a = settings().get()
        val r = Updater.Release(newer(), "x.apk", "https://example.test/x.apk", 100)
        Updater.show(Updater.State.Downloading(r, 42))
        ShadowLooper.idleMainLooper()
        assertEquals(context.getString(R.string.downloading_percent, r.version, 42), status(a))
        assertEquals(View.VISIBLE, a.findViewById<View>(R.id.update_progress).visibility)
        assertFalse(a.findViewById<View>(R.id.check_update).isEnabled)
    }
}
