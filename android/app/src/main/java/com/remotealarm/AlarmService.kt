package com.remotealarm

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import androidx.core.app.NotificationCompat

/** Rings the alarm: sound, vibration and a full-screen notification that opens [RingActivity]. */
class AlarmService : Service() {
    companion object {
        const val ACTION_RING = "com.remotealarm.RING"
        const val ACTION_DISMISS = "com.remotealarm.DISMISS"
        const val ACTION_SNOOZE = "com.remotealarm.SNOOZE"
        private const val CHANNEL_ID = "alarm_ringing"
        private const val NOTIFICATION_ID = 42
        private const val AUTO_STOP_MS = 10L * 60 * 1000

        /** The alarm ringing right now, if any. RingActivity watches this. */
        @Volatile var ringingAlarmId: String? = null
            private set
        var onStopped: (() -> Unit)? = null

        fun createChannel(context: Context) {
            context.getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL_ID, context.getString(R.string.channel_ringing), NotificationManager.IMPORTANCE_HIGH).apply {
                    setSound(null, null) // the service plays the sound itself
                    enableVibration(false)
                    lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                },
            )
        }

        fun dismiss(context: Context) = context.startService(Intent(context, AlarmService::class.java).setAction(ACTION_DISMISS))
        fun snooze(context: Context) = context.startService(Intent(context, AlarmService::class.java).setAction(ACTION_SNOOZE))
    }

    private var player: MediaPlayer? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private val handler = Handler(Looper.getMainLooper())
    private val autoStop = Runnable { stopRinging() }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_RING -> {
                val id = intent.getStringExtra(AlarmScheduler.EXTRA_ALARM_ID) ?: return stopAndReturn()
                startRinging(id)
            }
            ACTION_SNOOZE -> {
                ringingAlarmId?.let { id ->
                    val at = System.currentTimeMillis() + AlarmStore.snoozeMinutes(this) * 60_000L
                    AlarmStore.setSnooze(this, id, at)
                    AlarmScheduler.reschedule(this)
                }
                stopRinging()
            }
            ACTION_DISMISS -> stopRinging()
            else -> if (ringingAlarmId == null) return stopAndReturn()
        }
        return START_NOT_STICKY
    }

    private fun stopAndReturn(): Int {
        stopSelf()
        return START_NOT_STICKY
    }

    private fun startRinging(id: String) {
        stopSound()
        ringingAlarmId = id
        val alarm = AlarmStore.get(this, id)
        startForeground(NOTIFICATION_ID, buildNotification(alarm))
        AlarmStore.notifyChanged() // the main screen shows a ringing alarm as on

        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "RemoteAlarm:ringing")
            .apply { acquire(AUTO_STOP_MS + 5_000) }

        val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
        player = runCatching {
            MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build(),
                )
                setDataSource(this@AlarmService, uri)
                isLooping = true
                prepare()
                start()
            }
        }.getOrNull()

        getSystemService(Vibrator::class.java)?.vibrate(
            VibrationEffect.createWaveform(longArrayOf(0, 800, 600), 0),
            AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build(),
        )

        handler.removeCallbacks(autoStop)
        handler.postDelayed(autoStop, AUTO_STOP_MS)
    }

    private fun buildNotification(alarm: Alarm?): Notification {
        val full = PendingIntent.getActivity(
            this, 10, Intent(this, RingActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_USER_ACTION),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        fun action(a: String, code: Int) = PendingIntent.getService(
            this, code, Intent(this, AlarmService::class.java).setAction(a),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val title = alarm?.let { AlarmSchedule.formatTime(this, it.hour, it.minute) } ?: getString(R.string.app_name)
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_alarm)
            .setContentTitle(title)
            .setContentText(alarm?.label?.ifBlank { null } ?: getString(R.string.alarm_ringing))
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setFullScreenIntent(full, true)
            .setContentIntent(full)
            .addAction(0, getString(R.string.snooze), action(ACTION_SNOOZE, 11))
            .addAction(0, getString(R.string.dismiss), action(ACTION_DISMISS, 12))
            .build()
    }

    private fun stopSound() {
        player?.runCatching { stop(); release() }
        player = null
        getSystemService(Vibrator::class.java)?.cancel()
    }

    private fun stopRinging() {
        handler.removeCallbacks(autoStop)
        stopSound()
        ringingAlarmId = null
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        stopForeground(true)
        stopSelf()
        onStopped?.invoke()
        AlarmStore.notifyChanged()
    }

    override fun onDestroy() {
        handler.removeCallbacks(autoStop)
        stopSound()
        ringingAlarmId = null
        wakeLock?.let { if (it.isHeld) it.release() }
        onStopped?.invoke()
        AlarmStore.notifyChanged()
        super.onDestroy()
    }
}
