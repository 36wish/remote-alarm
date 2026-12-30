package com.remotealarm

import android.content.Intent
import android.view.MotionEvent
import android.view.View
import android.widget.EditText
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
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
import org.robolectric.fakes.RoboMenu
import org.robolectric.shadows.ShadowSettings
import kotlin.math.cos
import kotlin.math.sin

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = TestApp::class, qualifiers = "w390dp-h844dp-xxhdpi")
class EditAlarmActivityTest {
    private val context get() = ApplicationProvider.getApplicationContext<TestApp>()

    @Before
    fun clear() {
        context.getSharedPreferences("remote_alarm", 0).edit().clear().commit()
        ShadowSettings.set24HourTimeFormat(false)
    }

    private fun launch(id: String? = null) = Robolectric.buildActivity(
        EditAlarmActivity::class.java,
        Intent(context, EditAlarmActivity::class.java).apply { if (id != null) putExtra(EditAlarmActivity.EXTRA_ID, id) },
    ).setup()

    /** Taps the clock face at the given step (0-11 around the dial). */
    private fun tapClock(clock: ClockFaceView, index: Int, inner: Boolean = false) {
        val r = clock.width / 2f * (if (inner) 58f else 90f) / 112f
        val a = Math.toRadians(index * 30.0)
        val x = clock.width / 2f + (r * sin(a)).toFloat()
        val y = clock.height / 2f - (r * cos(a)).toFloat()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val e = MotionEvent.obtain(0, 0, action, x, y, 0)
            clock.dispatchTouchEvent(e)
            e.recycle()
        }
    }

    @Test
    fun newAlarmStartsAt7AndSavesFromTheTopBar() {
        val controller = launch()
        val a = controller.get()
        assertEquals("7", a.findViewById<EditText>(R.id.hour_box).text.toString())
        assertEquals("00", a.findViewById<EditText>(R.id.minute_box).text.toString())
        assertEquals(View.VISIBLE, a.findViewById<View>(R.id.am_pm).visibility)
        assertFalse("the label isn't focused on open", a.findViewById<View>(R.id.label).hasFocus())

        val menu = RoboMenu(a).also { a.onCreateOptionsMenu(it) }
        assertFalse("no delete on a new alarm", menu.findItem(R.id.action_delete).isVisible)
        assertTrue(menu.findItem(R.id.action_save).isVisible)

        shadowOf(a).clickMenuItem(R.id.action_save)
        val saved = AlarmStore.all(context).single()
        assertEquals(7, saved.hour)
        assertEquals(0, saved.minute)
        assertTrue(a.isFinishing)
    }

    @Test
    fun clockPicksHourThenMinuteAndPmSwitches() {
        val a = launch().get()
        val clock = a.findViewById<ClockFaceView>(R.id.clock)
        tapClock(clock, 6) // 6 o'clock
        assertEquals("6", a.findViewById<EditText>(R.id.hour_box).text.toString())
        assertEquals("the face moves on to minutes", ClockFaceView.Mode.MINUTE, clock.mode)
        tapClock(clock, 9) // 45 minutes
        assertEquals("45", a.findViewById<EditText>(R.id.minute_box).text.toString())

        a.findViewById<TextView>(R.id.pm).performClick()
        a.findViewById<EditText>(R.id.hour_box).performClick()
        assertEquals(ClockFaceView.Mode.HOUR, clock.mode)

        shadowOf(a).clickMenuItem(R.id.action_save)
        val saved = AlarmStore.all(context).single()
        assertEquals(18, saved.hour)
        assertEquals(45, saved.minute)
    }

    @Test
    fun editChangesTimeAndDaysAndKeepsTheId() {
        val original = Alarm(hour = 6, minute = 45, days = listOf(1, 2, 3, 4, 5), label = "Work")
        AlarmStore.upsert(context, original)
        val a = launch(original.id).get()
        assertEquals("6", a.findViewById<EditText>(R.id.hour_box).text.toString())
        assertEquals("45", a.findViewById<EditText>(R.id.minute_box).text.toString())
        assertTrue(RoboMenu(a).also { a.onCreateOptionsMenu(it) }.findItem(R.id.action_delete).isVisible)

        a.findViewById<EditText>(R.id.minute_box).performClick()
        tapClock(a.findViewById(R.id.clock), 6) // 30 minutes
        a.findViewById<View>(1006).performClick() // Saturday on
        shadowOf(a).clickMenuItem(R.id.action_save)

        val saved = AlarmStore.all(context).single()
        assertEquals(original.id, saved.id)
        assertEquals(6, saved.hour)
        assertEquals(30, saved.minute)
        assertEquals(listOf(1, 2, 3, 4, 5, 6), saved.days)
        assertEquals("Work", saved.label)
        assertTrue(saved.updatedAt > original.updatedAt)
    }

    @Test
    fun deleteFromTheTopBarRemovesTheAlarm() {
        val original = Alarm(hour = 9, minute = 0, days = listOf(6, 7))
        AlarmStore.upsert(context, original)
        val a = launch(original.id).get()
        shadowOf(a).clickMenuItem(R.id.action_delete)
        assertNull(AlarmStore.get(context, original.id))
        assertTrue("kept as a tombstone for the server", AlarmStore.allIncludingDeleted(context).single().deleted)
        assertTrue(a.isFinishing)
    }

    @Test
    fun typingTheTime() {
        val a = launch().get()
        a.findViewById<View>(R.id.input_mode).performClick()
        assertEquals(View.GONE, a.findViewById<View>(R.id.clock).visibility)
        a.findViewById<EditText>(R.id.hour_box).setText("11")
        a.findViewById<EditText>(R.id.minute_box).setText("05")
        shadowOf(a).clickMenuItem(R.id.action_save)
        val saved = AlarmStore.all(context).single()
        assertEquals(11, saved.hour)
        assertEquals(5, saved.minute)
    }

    @Test
    fun typedTimeThatIsInvalidIsNotSaved() {
        val a = launch().get()
        a.findViewById<View>(R.id.input_mode).performClick()
        a.findViewById<EditText>(R.id.hour_box).setText("13")
        shadowOf(a).clickMenuItem(R.id.action_save)
        assertTrue(AlarmStore.all(context).isEmpty())
        assertFalse(a.isFinishing)
    }

    @Test
    fun twentyFourHourPhonesUseTheInnerRingAndNoAmPm() {
        ShadowSettings.set24HourTimeFormat(true)
        val a = launch().get()
        assertEquals(View.GONE, a.findViewById<View>(R.id.am_pm).visibility)
        assertEquals("07", a.findViewById<EditText>(R.id.hour_box).text.toString())
        tapClock(a.findViewById(R.id.clock), 9, inner = true) // 21
        assertEquals("21", a.findViewById<EditText>(R.id.hour_box).text.toString())
        shadowOf(a).clickMenuItem(R.id.action_save)
        assertEquals(21, AlarmStore.all(context).single().hour)
    }

    @Test
    fun keepsThePickedTimeWhenTheScreenRotates() {
        val controller = launch()
        tapClock(controller.get().findViewById(R.id.clock), 5)
        controller.recreate()
        assertEquals("5", controller.get().findViewById<EditText>(R.id.hour_box).text.toString())
        assertEquals(ClockFaceView.Mode.MINUTE, controller.get().findViewById<ClockFaceView>(R.id.clock).mode)
    }

    private fun centreX(v: View): Int {
        val loc = IntArray(2)
        v.getLocationInWindow(loc)
        return loc[0] + v.width / 2
    }

    private fun assertColonCentred(a: EditAlarmActivity) {
        val screen = a.window.decorView.width
        val colon = centreX(a.findViewById(R.id.time_colon))
        assertTrue("colon at $colon, screen middle ${screen / 2}", kotlin.math.abs(colon - screen / 2) <= 2)
        assertTrue("colon in line with the clock", kotlin.math.abs(colon - centreX(a.findViewById(R.id.clock))) <= 2)
    }

    private fun assertAmPmOnScreen(a: EditAlarmActivity) {
        val loc = IntArray(2)
        val pm = a.findViewById<View>(R.id.pm)
        pm.getLocationInWindow(loc)
        assertTrue("AM/PM fits on screen", loc[0] + pm.width <= a.window.decorView.width)
        val minute = a.findViewById<View>(R.id.minute_box)
        val mloc = IntArray(2)
        minute.getLocationInWindow(mloc)
        assertTrue("AM/PM doesn't overlap the minute box", mloc[0] + minute.width <= loc[0])
    }

    @Test
    fun colonIsInTheMiddleOfTheScreen() {
        val a = launch().get()
        assertColonCentred(a)
        assertAmPmOnScreen(a)
    }

    @Test
    @Config(qualifiers = "w320dp-h568dp-xhdpi")
    fun colonStaysCentredAndAmPmFitsOnASmallScreen() {
        val a = launch().get()
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        assertColonCentred(a)
        assertAmPmOnScreen(a)
        assertEquals(
            "both boxes keep the same width",
            a.findViewById<View>(R.id.hour_box).width,
            a.findViewById<View>(R.id.minute_box).width,
        )
    }

    @Test
    fun colonIsCentredOnTwentyFourHourPhones() {
        ShadowSettings.set24HourTimeFormat(true)
        assertColonCentred(launch().get())
    }

    @Test
    @Config(qualifiers = "en-rNZ")
    fun amPmAreCapitalsInNewZealandEnglish() {
        assertEquals("NZ", java.util.Locale.getDefault().country)
        val a = launch().get()
        assertEquals("AM", a.findViewById<TextView>(R.id.am).text.toString())
        assertEquals("PM", a.findViewById<TextView>(R.id.pm).text.toString())
    }

    // ---- the colon's dots sit on the middle of the digits ----

    private fun windowY(v: View): Int { val l = IntArray(2); v.getLocationInWindow(l); return l[1] }

    private fun assertColonOnDigits(a: EditAlarmActivity, what: String) {
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        val box = a.findViewById<EditText>(R.id.hour_box)
        val colon = a.findViewById<ColonView>(R.id.time_colon)
        val text = box.text.toString()
        val bounds = android.graphics.Rect()
        box.paint.getTextBounds(text, 0, text.length, bounds)
        val digitsTop = windowY(box) + box.baseline + bounds.top
        val digitsBottom = windowY(box) + box.baseline + bounds.bottom
        val digitsMiddle = (digitsTop + digitsBottom) / 2f
        val dotsMiddle = windowY(colon) + colon.dotsCenterY
        assertTrue("$what: dots at $dotsMiddle, digits' middle at $digitsMiddle", kotlin.math.abs(dotsMiddle - digitsMiddle) <= 1.5f)
        val topDot = dotsMiddle - colon.dotSpacing / 2 - colon.dotRadius
        val bottomDot = dotsMiddle + colon.dotSpacing / 2 + colon.dotRadius
        assertTrue("$what: dots stay within the digits' height", topDot >= digitsTop && bottomDot <= digitsBottom)
        // The digits fit inside their box, so nothing is cut off.
        for (b in listOf(box, a.findViewById<EditText>(R.id.minute_box))) {
            val t = b.text.toString()
            assertTrue("$what: '$t' fits the box's width", b.paint.measureText(t) <= b.width)
            val r = android.graphics.Rect()
            b.paint.getTextBounds(t, 0, t.length, r)
            assertTrue("$what: '$t' fits the box's height", b.baseline + r.top >= 0 && b.baseline + r.bottom <= b.height)
        }
    }

    @Test
    fun colonDotsAreCentredOnTheDigits() {
        assertColonOnDigits(launch().get(), "new, 12-hour")
        val original = Alarm(hour = 6, minute = 45, days = listOf(1))
        AlarmStore.upsert(context, original)
        assertColonOnDigits(launch(original.id).get(), "edit, 12-hour")
        val typing = launch(original.id).get()
        typing.findViewById<View>(R.id.input_mode).performClick()
        assertColonOnDigits(typing, "typing")
        ShadowSettings.set24HourTimeFormat(true)
        assertColonOnDigits(launch().get(), "new, 24-hour")
    }

    @Test
    fun colonDotsAreCentredWithLargeText() {
        for (scale in listOf(1.15f, 1.3f, 2.0f)) {
            org.robolectric.RuntimeEnvironment.setFontScale(scale)
            assertColonOnDigits(launch().get(), "12-hour at font scale $scale")
            ShadowSettings.set24HourTimeFormat(true)
            assertColonOnDigits(launch().get(), "24-hour at font scale $scale")
            ShadowSettings.set24HourTimeFormat(false)
        }
        org.robolectric.RuntimeEnvironment.setFontScale(1f)
    }

    @Test
    @Config(qualifiers = "w320dp-h568dp-xhdpi")
    fun colonDotsAreCentredOnASmallScreenWithLargeText() {
        org.robolectric.RuntimeEnvironment.setFontScale(1.3f)
        assertColonOnDigits(launch().get(), "small screen, large text")
        org.robolectric.RuntimeEnvironment.setFontScale(1f)
    }
}
