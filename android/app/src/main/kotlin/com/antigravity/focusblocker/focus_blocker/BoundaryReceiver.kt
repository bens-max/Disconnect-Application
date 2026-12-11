package com.antigravity.focusblocker.focus_blocker

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat

class BoundaryReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
        if (context == null) return
        val action = intent?.action
        if (action == Intent.ACTION_TIME_CHANGED ||
            action == Intent.ACTION_TIMEZONE_CHANGED ||
            action == Intent.ACTION_DATE_CHANGED
        ) {
            rescheduleAfterClockChange(context)
            return
        }

        reconcile(context)
    }

    private fun rescheduleAfterClockChange(context: Context) {
        val prefs = context.getSharedPreferences(BlockingState.PREFS_NAME, Context.MODE_PRIVATE)
        BlockingState.migrateLegacySchedules(prefs)
        val now = System.currentTimeMillis()
        if (!BlockingState.hasConfiguredSession(prefs, now)) return
        val triggerAt = if (BlockingState.isBlockingNow(prefs, now)) {
            now + RECONCILE_DELAY_MILLIS
        } else {
            BlockingState.nextBlockingBoundary(prefs, now)
        }
        scheduleReconciliation(context, (triggerAt - now).coerceAtLeast(RECONCILE_DELAY_MILLIS))
    }

    companion object {
        private const val TAG = "BoundaryReceiver"
        private const val ACTION_RECONCILE = "com.disconnect.RECONCILE_BOUNDARY"
        private const val REQUEST_CODE = 1002
        private const val NOTICE_ID = 1003
        private const val CHANNEL_ID = "disconnect_recovery"
        private const val RECONCILE_DELAY_MILLIS = 1_000L

        fun reconcile(
            context: Context,
            prefs: SharedPreferences = context.getSharedPreferences(
                BlockingState.PREFS_NAME,
                Context.MODE_PRIVATE,
            ),
        ): Boolean {
            BlockingState.migrateLegacySchedules(prefs)
            val nowWall = System.currentTimeMillis()
            BlockingState.clearExpiredOneShotState(prefs, nowWall)
            val schedulesEnabled = BlockingState.hasSchedules(prefs)
            val blockingEnabled = prefs.getBoolean(
                BlockingState.PREF_IS_BLOCKING_ACTIVE,
                false,
            )
            val hasBlockedApps = !prefs.getStringSet(
                BlockingState.PREF_BLOCKED_APPS,
                emptySet(),
            ).isNullOrEmpty()
            val wholeDevice = prefs.getBoolean(
                BlockingState.PREF_WHOLE_DEVICE_MODE,
                false,
            )
            val hasStaleOneShotState =
                prefs.contains(BlockingState.PREF_BLOCK_END_TIME) ||
                    prefs.contains(BlockingState.PREF_BLOCK_END_ELAPSED) ||
                    prefs.contains(BlockingState.PREF_PAUSE_UNTIL_WALL) ||
                    prefs.contains(BlockingState.PREF_PAUSE_UNTIL_ELAPSED)

            if (!blockingEnabled || (!hasBlockedApps && !wholeDevice)) {
                if (blockingEnabled || schedulesEnabled || hasStaleOneShotState) {
                    SessionRepository(prefs).stop()
                }
                context.stopService(Intent(context, AppBlockingService::class.java))
                cancelReconciliation(context)
                return true
            }

            val isPaused = BlockingState.isPaused(prefs)
            val isActive = BlockingState.isBlockingNow(prefs, nowWall)
            if (schedulesEnabled && !isActive || isPaused) {
                prefs.edit()
                    .putBoolean(BlockingState.PREF_NATIVE_SERVICE_ACTIVE, false)
                    .apply()
                context.stopService(Intent(context, AppBlockingService::class.java))
                val nextBoundary = BlockingState.nextBlockingBoundary(prefs, nowWall)
                scheduleReconciliation(
                    context,
                    (nextBoundary - nowWall).coerceAtLeast(RECONCILE_DELAY_MILLIS),
                )
                return true
            }

            if (!schedulesEnabled &&
                BlockingState.remainingSessionMillis(prefs) <= 0L
            ) {
                SessionRepository(prefs).stop()
                context.stopService(Intent(context, AppBlockingService::class.java))
                cancelReconciliation(context)
                return true
            }

            try {
                val serviceIntent = Intent(context, AppBlockingService::class.java).apply {
                    action = AppBlockingService.ACTION_RECONCILE_BOUNDARY
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(serviceIntent)
                } else {
                    context.startService(serviceIntent)
                }
                return true
            } catch (error: IllegalStateException) {
                Log.e(TAG, "Background service start was rejected at a schedule boundary", error)
                scheduleReconciliation(context, 60_000L)
                showOpenAppNotice(context)
                return false
            } catch (error: SecurityException) {
                Log.e(TAG, "Service start permission was denied at a schedule boundary", error)
                scheduleReconciliation(context, 60_000L)
                showOpenAppNotice(context)
                return false
            }
        }

        fun scheduleReconciliation(context: Context, delayMillis: Long) {
            val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            val pendingIntent = reconciliationPendingIntent(context)
            val triggerAt = System.currentTimeMillis() + delayMillis.coerceAtLeast(1L)
            try {
                if (BlockingState.canScheduleExactAlarms(alarmManager)) {
                    alarmManager.setExactAndAllowWhileIdle(
                        AlarmManager.RTC_WAKEUP,
                        triggerAt,
                        pendingIntent,
                    )
                } else {
                    alarmManager.setAndAllowWhileIdle(
                        AlarmManager.RTC_WAKEUP,
                        triggerAt,
                        pendingIntent,
                    )
                }
            } catch (error: SecurityException) {
                Log.e(TAG, "Could not schedule boundary reconciliation", error)
                showOpenAppNotice(context)
            }
        }

        private fun cancelReconciliation(context: Context) {
            val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            alarmManager.cancel(reconciliationPendingIntent(context))
        }

        fun reconciliationPendingIntent(context: Context): PendingIntent =
            PendingIntent.getBroadcast(
                context,
                REQUEST_CODE,
                Intent(context, BoundaryReceiver::class.java).setAction(ACTION_RECONCILE),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )

        private fun showOpenAppNotice(context: Context) {
            if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val manager =
                    context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                manager.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_ID,
                        "Schedule recovery",
                        NotificationManager.IMPORTANCE_DEFAULT,
                    ),
                )
            }
            val openIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val contentIntent = PendingIntent.getActivity(
                context,
                NOTICE_ID,
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            try {
                NotificationManagerCompat.from(context).notify(
                    NOTICE_ID,
                    NotificationCompat.Builder(context, CHANNEL_ID)
                        .setSmallIcon(android.R.drawable.ic_lock_idle_lock)
                        .setContentTitle("Disconnect needs attention")
                        .setContentText("Open the app to reconcile your blocking schedule.")
                        .setContentIntent(contentIntent)
                        .setAutoCancel(true)
                        .build(),
                )
            } catch (error: SecurityException) {
                Log.w(TAG, "Could not post a schedule recovery notification", error)
            }
        }
    }
}
