package com.antigravity.focusblocker.focus_blocker

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock

/**
 * Restarts a still-active blocking session after a reboot or an app update.
 */
class BootCompletedReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context?, intent: Intent?) {
        val action = intent?.action
        if (context == null ||
            (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED)
        ) {
            return
        }

        val prefs = context.getSharedPreferences(BlockingState.PREFS_NAME, Context.MODE_PRIVATE)
        BlockingState.migrateLegacySchedules(prefs)
        if (action == Intent.ACTION_BOOT_COMPLETED) {
            BlockingState.reanchorPauseAfterReboot(prefs)
        }
        val isBlockingActive = prefs.getBoolean(BlockingState.PREF_IS_BLOCKING_ACTIVE, false)
        val blockEndTime = prefs.getLong(BlockingState.PREF_BLOCK_END_TIME, 0L)

        if (BlockingState.hasSchedules(prefs)) {
            if (!isBlockingActive) {
                clearState(prefs)
                return
            }
            val blockedApps = prefs.getStringSet(BlockingState.PREF_BLOCKED_APPS, emptySet())
                ?.toList() ?: emptyList()
            if (blockedApps.isEmpty()) {
                clearState(prefs)
                return
            }
            // A one-time session can coexist with schedules. ElapsedRealtime
            // restarted, so re-anchor its remaining time from the wall clock.
            BlockingState.reanchorSessionAfterReboot(prefs)
            BoundaryReceiver.reconcile(context)
            return
        }

        if (isBlockingActive && blockEndTime > System.currentTimeMillis()) {
            val blockedApps = prefs.getStringSet(BlockingState.PREF_BLOCKED_APPS, emptySet())
                ?.toList() ?: emptyList()
            val wholeDevice = prefs.getBoolean(BlockingState.PREF_WHOLE_DEVICE_MODE, false)
            if (blockedApps.isEmpty() && !wholeDevice) {
                clearState(prefs)
                return
            }

            // ElapsedRealtime restarts at zero after a reboot. Re-anchor the
            // in-process countdown to the wall-clock end time.
            prefs.edit()
                .putLong(
                    BlockingState.PREF_BLOCK_END_ELAPSED,
                    SystemClock.elapsedRealtime() + (blockEndTime - System.currentTimeMillis()),
                )
                .apply()

            BoundaryReceiver.reconcile(context)
            return
        }

        if (isBlockingActive) {
            // The session expired while the device was off.
            clearState(prefs)
        }
    }

    private fun clearState(prefs: android.content.SharedPreferences) {
        SessionRepository(prefs).stop()
    }
}
