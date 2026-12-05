package com.antigravity.focusblocker.focus_blocker

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.app.AlarmManager
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import java.util.Date

/**
 * Foreground service that owns the session state and the persistent
 * notification.
 *
 * It does not tick. The notification uses a system-rendered chronometer and a
 * single Handler callback is scheduled for the next state change (session end
 * or schedule boundary). This keeps wakeups near zero while a session is idle.
 */
class AppBlockingService : Service() {

    private lateinit var sharedPreferences: SharedPreferences
    private var screenOnReceiver: ScreenOnReceiver? = null

    private val handler = Handler(Looper.getMainLooper())
    private val boundaryRunnable = Runnable { onBoundaryReached() }

    private val notificationId = 1001
    private val channelId = "disconnect_focus_session_v2"
    private val legacyChannelId = "focus_blocker_channel"

    companion object {
        private const val TAG = "AppBlockingService"
        const val ACTION_START_BLOCKING = "com.antigravity.focusblocker.START_BLOCKING"
        const val ACTION_STOP_BLOCKING = "com.antigravity.focusblocker.STOP_BLOCKING"
        const val ACTION_RECONCILE_BOUNDARY = "com.antigravity.focusblocker.RECONCILE_BOUNDARY"
    }

    override fun onCreate() {
        super.onCreate()
        sharedPreferences = getSharedPreferences(BlockingState.PREFS_NAME, MODE_PRIVATE)
        BlockingState.migrateLegacySchedules(sharedPreferences)
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START_BLOCKING -> startBlockingSession()
            ACTION_STOP_BLOCKING -> {
                stopBlockingSession()
                return START_NOT_STICKY
            }
            ACTION_RECONCILE_BOUNDARY -> {
                if (!promoteToForeground()) {
                    return START_NOT_STICKY
                }
                reconcileBoundary()
            }
            else -> restoreBlockingSession()
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startBlockingSession() {
        cancelScheduledWork()
        cancelBoundaryAlarm()
        if (!promoteToForeground()) return
        val nowWall = System.currentTimeMillis()
        val endTimeWall = sharedPreferences.getLong(BlockingState.PREF_BLOCK_END_TIME, 0L)
        val remainingWall = endTimeWall - nowWall
        if (!sharedPreferences.getBoolean(BlockingState.PREF_IS_BLOCKING_ACTIVE, false) ||
            remainingWall <= 0L
        ) {
            stopBlockingSession()
            return
        }

        val remaining = BlockingState.remainingSessionMillis(sharedPreferences)
        if (remaining <= 0L) {
            stopBlockingSession()
            return
        }
        if (BlockingState.isPaused(sharedPreferences)) {
            pauseOneShotSession()
            return
        }
        val wholeDevice = sharedPreferences.getBoolean(BlockingState.PREF_WHOLE_DEVICE_MODE, false)

        if (wholeDevice) registerScreenOnReceiver() else unregisterScreenOnReceiver()
        scheduleCallback(remaining)
        scheduleBoundaryAlarm(nowWall + remaining)
    }

    /**
     * Called by the system after START_STICKY restart (null intent) or after a
     * reboot/package update.
     */
    private fun restoreBlockingSession() {
        if (!promoteToForeground()) return
        if (BlockingState.hasSchedules(sharedPreferences)) {
            reconcileScheduleBoundary()
            return
        }

        if (!sharedPreferences.getBoolean(BlockingState.PREF_IS_BLOCKING_ACTIVE, false) ||
            BlockingState.remainingSessionMillis(sharedPreferences) <= 0L
        ) {
            stopBlockingSession()
            return
        }
        if (BlockingState.isPaused(sharedPreferences)) {
            pauseOneShotSession()
            return
        }

        val wholeDevice = sharedPreferences.getBoolean(
            BlockingState.PREF_WHOLE_DEVICE_MODE,
            false,
        )
        if (wholeDevice) registerScreenOnReceiver() else unregisterScreenOnReceiver()
        scheduleCallback(BlockingState.remainingSessionMillis(sharedPreferences))
        scheduleBoundaryAlarm(
            System.currentTimeMillis() + BlockingState.remainingSessionMillis(sharedPreferences),
        )
    }

    private fun stopBlockingSession() {
        cancelScheduledWork()
        cancelBoundaryAlarm()
        unregisterScreenOnReceiver()
        SessionRepository(this).stop()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun onBoundaryReached() {
        reconcileBoundary()
    }

    private fun scheduleCallback(delayMillis: Long) {
        handler.removeCallbacks(boundaryRunnable)
        handler.postDelayed(boundaryRunnable, delayMillis.coerceAtLeast(1L))
    }

    private fun scheduleNextDailyBoundary(isActive: Boolean) {
        val now = System.currentTimeMillis()
        val boundary = BlockingState.nextBlockingBoundary(sharedPreferences, now)
        if (isActive) {
            scheduleCallback((boundary - now).coerceAtLeast(1_000L))
        } else {
            cancelScheduledWork()
        }
        scheduleBoundaryAlarm(boundary)
    }

    private fun reconcileScheduleBoundary() {
        val now = System.currentTimeMillis()
        val active = BlockingState.isBlockingNow(sharedPreferences, now)
        if (active) {
            if (!promoteToForeground()) return
            updateNotification()
        } else {
            sharedPreferences.edit()
                .putBoolean(BlockingState.PREF_NATIVE_SERVICE_ACTIVE, false)
                .apply()
        }
        scheduleNextDailyBoundary(active)
        if (!active) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun reconcileBoundary() {
        if (BlockingState.hasSchedules(sharedPreferences)) {
            reconcileScheduleBoundary()
        } else if (!sharedPreferences.getBoolean(BlockingState.PREF_IS_BLOCKING_ACTIVE, false) ||
            BlockingState.remainingSessionMillis(sharedPreferences) <= 0L
        ) {
            stopBlockingSession()
        } else if (BlockingState.isPaused(sharedPreferences)) {
            pauseOneShotSession()
        } else {
            if (!promoteToForeground()) return
            val remaining = BlockingState.remainingSessionMillis(sharedPreferences)
            scheduleCallback(remaining)
            scheduleBoundaryAlarm(System.currentTimeMillis() + remaining)
        }
    }

    private fun pauseOneShotSession() {
        cancelScheduledWork()
        unregisterScreenOnReceiver()
        sharedPreferences.edit()
            .putBoolean(BlockingState.PREF_NATIVE_SERVICE_ACTIVE, false)
            .apply()
        val boundary = BlockingState.nextBlockingBoundary(sharedPreferences)
        if (boundary > System.currentTimeMillis()) {
            scheduleBoundaryAlarm(boundary)
        }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun scheduleBoundaryAlarm(boundaryMillis: Long) {
        val alarmManager = getSystemService(ALARM_SERVICE) as AlarmManager
        val pendingIntent = boundaryPendingIntent()
        if (!BlockingState.canScheduleExactAlarms(alarmManager)) {
            Log.w(TAG, "Exact alarm permission is not granted; using an inexact boundary alarm")
            alarmManager.setAndAllowWhileIdle(
                AlarmManager.RTC_WAKEUP,
                boundaryMillis,
                pendingIntent,
            )
            return
        }
        try {
            alarmManager.setExactAndAllowWhileIdle(
                AlarmManager.RTC_WAKEUP,
                boundaryMillis,
                pendingIntent,
            )
        } catch (_: SecurityException) {
            Log.w(TAG, "Exact alarm permission was revoked; using an inexact boundary alarm")
            alarmManager.setAndAllowWhileIdle(
                AlarmManager.RTC_WAKEUP,
                boundaryMillis,
                pendingIntent,
            )
        }
    }

    private fun cancelBoundaryAlarm() {
        val alarmManager = getSystemService(ALARM_SERVICE) as AlarmManager
        alarmManager.cancel(boundaryPendingIntent())
    }

    private fun boundaryPendingIntent(): PendingIntent =
        BoundaryReceiver.reconciliationPendingIntent(this)

    private fun cancelScheduledWork() {
        handler.removeCallbacks(boundaryRunnable)
    }

    private fun promoteToForeground(): Boolean {
        try {
            startForeground(notificationId, buildNotification())
            sharedPreferences.edit()
                .putBoolean(BlockingState.PREF_NATIVE_SERVICE_ACTIVE, true)
                .putLong(
                    BlockingState.PREF_LAST_BLOCKING_TRANSITION,
                    System.currentTimeMillis(),
                )
                .apply()
            return true
        } catch (e: Exception) {
            // The manifest declares the specialUse foreground service type and
            // its permission, so this should not happen. Fail safely rather than
            // crashing the whole process.
            Log.e(TAG, "startForeground failed", e)
            stopBlockingSession()
            return false
        }
    }

    private fun updateNotification() {
        val notificationManager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        notificationManager.notify(notificationId, buildNotification())
    }

    private fun buildNotification(): Notification {
        val nowWall = System.currentTimeMillis()
        val title: String
        val text: String
        val countdownTarget: Long

        if (BlockingState.hasSchedules(sharedPreferences)) {
            val active = BlockingState.isScheduleActive(sharedPreferences, nowWall)
            countdownTarget = BlockingState.nextScheduleBoundary(
                sharedPreferences,
                nowWall,
            )
            title = if (active) "Disconnect is blocking apps" else "Disconnect schedule"
            text =
                if (active) {
                    "Blocked until ${formatTime(countdownTarget)}"
                } else {
                    "Next block starts at ${formatTime(countdownTarget)}"
                }
        } else {
            countdownTarget = nowWall + BlockingState.remainingSessionMillis(sharedPreferences)
            title = "Disconnect is active"
            text = "Selected apps are blocked"
        }

        val contentIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            contentIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        return NotificationCompat.Builder(this, channelId)
            .setContentTitle(title)
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_lock_idle_lock)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setShowWhen(true)
            .setWhen(countdownTarget)
            .setUsesChronometer(true)
            .setChronometerCountDown(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .build()
    }

    private fun formatTime(millis: Long): String {
        val formatter = android.text.format.DateFormat.getTimeFormat(this)
        return formatter.format(Date(millis))
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val notificationManager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        // Remove the old high-importance channel. Its vibration/lights and
        // importance cannot be changed after creation.
        notificationManager.deleteNotificationChannel(legacyChannelId)

        val channel = NotificationChannel(
            channelId,
            "Focus session",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "Shows the active Disconnect focus session"
            setShowBadge(false)
            enableLights(false)
            enableVibration(false)
            setSound(null, null)
        }
        notificationManager.createNotificationChannel(channel)
    }

    private fun registerScreenOnReceiver() {
        if (screenOnReceiver != null) return
        screenOnReceiver = ScreenOnReceiver()
        ContextCompat.registerReceiver(
            this,
            screenOnReceiver,
            IntentFilter(Intent.ACTION_SCREEN_ON),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
    }

    private fun unregisterScreenOnReceiver() {
        screenOnReceiver?.let {
            try {
                unregisterReceiver(it)
            } catch (_: IllegalArgumentException) {
                // Already unregistered; ignore.
            }
            screenOnReceiver = null
        }
    }

    override fun onDestroy() {
        cancelScheduledWork()
        unregisterScreenOnReceiver()
        super.onDestroy()
    }
}
