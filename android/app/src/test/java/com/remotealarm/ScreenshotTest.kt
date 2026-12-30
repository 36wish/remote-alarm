package com.remotealarm

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.test.core.app.ApplicationProvider
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowSettings
import java.io.File

/**
 * Renders the main screens to PNG files in app/build/screenshots, in light and dark, for checking against
 * the design. CI uploads them as the "screenshots" artifact. These only fail if a screen can't be drawn.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = TestApp::class, qualifiers = "w390dp-h844dp-xxhdpi")
class ScreenshotTest {
    private val context get() = ApplicationProvider.getApplicationContext<TestApp>()
    private val out = File(System.getProperty("user.dir"), "build/screenshots").apply { mkdirs() }

    @Before
    fun data() {
        context.getSharedPreferences("remote_alarm", 0).edit().clear().commit()
        ShadowSettings.set24HourTimeFormat(false)
        AlarmStore.upsert(context, Alarm(id = "work", hour = 6, minute = 45, days = listOf(1, 2, 3, 4, 5), label = "Work"))
        AlarmStore.upsert(context, Alarm(id = "weekend", hour = 9, minute = 0, days = listOf(6, 7), enabled = false))
    }

    private fun capture(activity: Activity, name: String) {
        ShadowLooper.idleMainLooper()
        val root = activity.window.decorView
        val bmp = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bmp))
        File(out, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun shootAll(suffix: String) {
        val edit = { id: String? ->
            Intent(context, EditAlarmActivity::class.java).apply { if (id != null) putExtra(EditAlarmActivity.EXTRA_ID, id) }
        }
        capture(Robolectric.buildActivity(EditAlarmActivity::class.java, edit(null)).setup().get(), "new-alarm-$suffix")
        capture(Robolectric.buildActivity(EditAlarmActivity::class.java, edit("work")).setup().get(), "edit-alarm-$suffix")
        val minutes = Robolectric.buildActivity(EditAlarmActivity::class.java, edit("work")).setup().get()
        minutes.findViewById<android.view.View>(R.id.minute_box).performClick()
        capture(minutes, "edit-alarm-minutes-$suffix")
        val typing = Robolectric.buildActivity(EditAlarmActivity::class.java, edit("work")).setup().get()
        typing.findViewById<android.view.View>(R.id.input_mode).performClick()
        capture(typing, "edit-alarm-typing-$suffix")
        capture(Robolectric.buildActivity(MainActivity::class.java).setup().get(), "main-$suffix")
        capture(Robolectric.buildActivity(SettingsActivity::class.java).setup().get(), "settings-$suffix")
        AlarmService::class.java.getDeclaredField("ringingAlarmId").apply { isAccessible = true }.set(null, "work")
        try {
            capture(Robolectric.buildActivity(RingActivity::class.java).setup().get(), "ringing-$suffix")
        } finally {
            AlarmService::class.java.getDeclaredField("ringingAlarmId").apply { isAccessible = true }.set(null, null)
        }
    }

    @Test
    fun light() = shootAll("light")

    @Test
    @Config(qualifiers = "+night")
    fun dark() = shootAll("dark")

    @Test
    fun twentyFourHour() {
        ShadowSettings.set24HourTimeFormat(true)
        capture(
            Robolectric.buildActivity(
                EditAlarmActivity::class.java,
                Intent(context, EditAlarmActivity::class.java).putExtra(EditAlarmActivity.EXTRA_ID, "work"),
            ).setup().get(),
            "edit-alarm-24h-light",
        )
    }

    @Test
    @Config(qualifiers = "en-rNZ-w320dp-h568dp-xhdpi")
    fun smallScreen() {
        capture(
            Robolectric.buildActivity(EditAlarmActivity::class.java, Intent(context, EditAlarmActivity::class.java)).setup().get(),
            "new-alarm-small-en-nz-light",
        )
    }

    @Test
    @Config(qualifiers = "+en-rNZ")
    fun newZealandEnglish() {
        capture(Robolectric.buildActivity(EditAlarmActivity::class.java, Intent(context, EditAlarmActivity::class.java)).setup().get(), "new-alarm-en-nz-light")
        capture(Robolectric.buildActivity(MainActivity::class.java).setup().get(), "main-en-nz-light")
        AlarmService::class.java.getDeclaredField("ringingAlarmId").apply { isAccessible = true }.set(null, "work")
        try {
            capture(Robolectric.buildActivity(RingActivity::class.java).setup().get(), "ringing-en-nz")
        } finally {
            AlarmService::class.java.getDeclaredField("ringingAlarmId").apply { isAccessible = true }.set(null, null)
        }
    }

    @Test
    @Config(qualifiers = "+en-rNZ-night")
    fun newZealandEnglishDark() {
        capture(
            Robolectric.buildActivity(
                EditAlarmActivity::class.java,
                Intent(context, EditAlarmActivity::class.java).putExtra(EditAlarmActivity.EXTRA_ID, "work"),
            ).setup().get(),
            "edit-alarm-en-nz-dark",
        )
    }

    private fun shootUpdates(suffix: String) {
        val r = Updater.Release("1.0.99", "remote-alarm-1.0.99.apk", "https://example.test/a.apk", 100)
        val states = listOf(
            "up-to-date" to Updater.State.UpToDate("1.0.17"),
            "available" to Updater.State.Available(r),
            "downloading" to Updater.State.Downloading(r, 42),
            "permission" to Updater.State.NeedsPermission(r, File("x.apk")),
            "failed" to Updater.State.Failed(context.getString(R.string.update_error_network), null),
        )
        for ((name, state) in states) {
            Updater.reset()
            Updater.show(state)
            val a = Robolectric.buildActivity(SettingsActivity::class.java).setup().get()
            a.findViewById<android.widget.ScrollView>(R.id.settings_scroll).scrollTo(0, 10_000)
            capture(a, "settings-update-$name-$suffix")
        }
        Updater.reset()
    }

    @Test
    fun updatesLight() = shootUpdates("light")

    @Test
    @Config(qualifiers = "+night")
    fun updatesDark() = shootUpdates("dark")

    @Test
    @Config(qualifiers = "+night")
    fun largeTextDark24Hour() {
        // Like Felix's phone: dark, 24-hour, larger text.
        ShadowSettings.set24HourTimeFormat(true)
        org.robolectric.RuntimeEnvironment.setFontScale(1.3f)
        try {
            capture(Robolectric.buildActivity(EditAlarmActivity::class.java, Intent(context, EditAlarmActivity::class.java)).setup().get(), "new-alarm-24h-large-text-dark")
        } finally {
            org.robolectric.RuntimeEnvironment.setFontScale(1f)
        }
    }

    @Test
    fun largeTextLight() {
        org.robolectric.RuntimeEnvironment.setFontScale(1.3f)
        try {
            val edit = Intent(context, EditAlarmActivity::class.java).putExtra(EditAlarmActivity.EXTRA_ID, "work")
            capture(Robolectric.buildActivity(EditAlarmActivity::class.java, edit).setup().get(), "edit-alarm-large-text-light")
            val typing = Robolectric.buildActivity(EditAlarmActivity::class.java, edit).setup().get()
            typing.findViewById<android.view.View>(R.id.input_mode).performClick()
            capture(typing, "edit-alarm-typing-large-text-light")
        } finally {
            org.robolectric.RuntimeEnvironment.setFontScale(1f)
        }
    }
}
