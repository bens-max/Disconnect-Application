package com.antigravity.focusblocker.focus_blocker

import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
import org.json.JSONArray

class SessionRepository(private val prefs: SharedPreferences) {
    constructor(context: Context) : this(
        context.getSharedPreferences(BlockingState.PREFS_NAME, Context.MODE_PRIVATE),
    )

    init {
        BlockingState.migrateLegacySchedules(prefs)
    }

    fun startOneShot(
        blockedApps: List<String>,
        endTimeMillis: Long,
        wholeDevice: Boolean,
    ) {
        require(!BlockingState.hasConfiguredSession(prefs)) {
            "Only one blocking session can be configured at a time"
        }
        require(
            !wholeDevice ||
                endTimeMillis - System.currentTimeMillis() <=
                BlockingState.MAX_WHOLE_DEVICE_DURATION_MILLIS,
        ) {
            "Whole-device sessions are limited to 12 hours"
        }
        val remaining = (endTimeMillis - System.currentTimeMillis()).coerceAtLeast(0L)
        prefs.edit().apply {
            putStringSet(BlockingState.PREF_BLOCKED_APPS, blockedApps.toSet())
            putLong(BlockingState.PREF_BLOCK_END_TIME, endTimeMillis)
            putLong(
                BlockingState.PREF_BLOCK_END_ELAPSED,
                SystemClock.elapsedRealtime() + remaining,
            )
            putBoolean(BlockingState.PREF_IS_BLOCKING_ACTIVE, true)
            putBoolean(BlockingState.PREF_DAILY_SCHEDULE_ENABLED, false)
            remove(BlockingState.PREF_DAILY_SCHEDULE_START)
            remove(BlockingState.PREF_DAILY_SCHEDULE_END)
            remove(BlockingState.PREF_SCHEDULES_JSON)
            removePause()
            putBoolean(BlockingState.PREF_WHOLE_DEVICE_MODE, wholeDevice)
            putBoolean(BlockingState.PREF_DEVICE_LOCK_REQUESTED, false)
            putLong(
                BlockingState.PREF_LAST_BLOCKING_TRANSITION,
                System.currentTimeMillis(),
            )
            check(commit()) { "Could not save the blocking session" }
        }
    }

    fun startSchedules(blockedApps: List<String>, schedulesJson: String) =
        synchronized(BlockingState) {
            val nowWall = System.currentTimeMillis()
            val schedules = BlockingState.parseSchedules(schedulesJson)
            require(blockedApps.isNotEmpty()) { "Select at least one app" }
            require(
                schedules.isNotEmpty() &&
                    JSONArray(schedulesJson).length() == schedules.size,
            ) { "At least one valid schedule is required" }
            require(!BlockingState.schedulesOverlap(schedules)) {
                "Schedule windows cannot overlap, including across midnight"
            }

            // A one-time session and schedules may coexist. The one-time
            // session owns the device until it expires, so a new schedule may
            // not start inside that remaining window.
            val oneTimeActive = BlockingState.hasActiveOneShotSession(prefs, nowWall)
            // The elapsed-realtime end is authoritative during a session; use
            // the remaining duration instead of the raw wall-clock value.
            val oneTimeEnd = nowWall +
                BlockingState.remainingSessionMillis(prefs, nowWall)
            if (oneTimeActive && oneTimeEnd > nowWall) {
                require(
                    schedules.none { schedule ->
                        BlockingState.scheduleConflictsWithRange(
                            schedule,
                            nowWall,
                            oneTimeEnd,
                        )
                    },
                ) {
                    "A schedule cannot start before the current one-time session ends"
                }
            }

            prefs.edit().apply {
                putStringSet(BlockingState.PREF_BLOCKED_APPS, blockedApps.toSet())
                putString(BlockingState.PREF_SCHEDULES_JSON, schedulesJson)
                putBoolean(BlockingState.PREF_IS_BLOCKING_ACTIVE, true)
                removeLegacyScheduleKeys(this)
                if (!oneTimeActive) {
                    putBoolean(BlockingState.PREF_WHOLE_DEVICE_MODE, false)
                    putBoolean(BlockingState.PREF_DEVICE_LOCK_REQUESTED, false)
                    remove(BlockingState.PREF_BLOCK_END_TIME)
                    remove(BlockingState.PREF_BLOCK_END_ELAPSED)
                    removePause()
                }
                putLong(BlockingState.PREF_LAST_BLOCKING_TRANSITION, nowWall)
                check(commit()) { "Could not save the blocking schedules" }
            }
        }

    fun stop() {
        prefs.edit().apply {
            putBoolean(BlockingState.PREF_IS_BLOCKING_ACTIVE, false)
            remove(BlockingState.PREF_BLOCK_END_TIME)
            remove(BlockingState.PREF_BLOCK_END_ELAPSED)
            remove(BlockingState.PREF_SCHEDULES_JSON)
            removePause()
            removeLegacyScheduleKeys(this)
            putBoolean(BlockingState.PREF_WHOLE_DEVICE_MODE, false)
            putBoolean(BlockingState.PREF_DEVICE_LOCK_REQUESTED, false)
            putBoolean(BlockingState.PREF_NATIVE_SERVICE_ACTIVE, false)
            putLong(
                BlockingState.PREF_LAST_BLOCKING_TRANSITION,
                System.currentTimeMillis(),
            )
            check(commit()) { "Could not clear the blocking session" }
        }
    }

    /**
     * Removes every scheduled window. A still-running one-time session is
     * kept so saving or removing schedules never cuts a one-time session
     * short. Returns true when a one-time session remains configured.
     */
    fun stopSchedules(): Boolean = synchronized(BlockingState) {
        val nowWall = System.currentTimeMillis()
        val keepOneShot = BlockingState.hasActiveOneShotSession(prefs, nowWall)
        if (!keepOneShot) {
            stop()
        } else {
            prefs.edit().apply {
                remove(BlockingState.PREF_SCHEDULES_JSON)
                removeLegacyScheduleKeys(this)
                putBoolean(BlockingState.PREF_IS_BLOCKING_ACTIVE, true)
                putLong(BlockingState.PREF_LAST_BLOCKING_TRANSITION, nowWall)
                check(commit()) { "Could not remove the blocking schedules" }
            }
        }
        keepOneShot
    }

    fun updateBlockedApps(blockedApps: List<String>): Boolean =
        synchronized(BlockingState) {
            val nowWall = System.currentTimeMillis()
            val nowElapsed = SystemClock.elapsedRealtime()
            if (BlockingState.isBlockingNow(prefs, nowWall, nowElapsed)) {
                val existing = prefs.getStringSet(
                    BlockingState.PREF_BLOCKED_APPS,
                    emptySet(),
                )?.toSet() ?: emptySet()
                require(existing.all { it in blockedApps }) {
                    "Cannot remove apps while blocking is active"
                }
            }
            prefs.edit()
                .putStringSet(BlockingState.PREF_BLOCKED_APPS, blockedApps.toSet())
                .commit()
        }

    fun pauseForFiveMinutes(
        nowWall: Long = System.currentTimeMillis(),
        nowElapsed: Long = SystemClock.elapsedRealtime(),
    ): Long = synchronized(BlockingState) {
        require(BlockingState.isBlockingNow(prefs, nowWall, nowElapsed)) {
            "Blocking must be active to take a pause"
        }
        val dayKey = BlockingState.localDayKey(nowWall)
        val usesToday = if (
            prefs.getInt(BlockingState.PREF_DAILY_PAUSE_DAY, 0) == dayKey
        ) {
            prefs.getInt(BlockingState.PREF_DAILY_PAUSE_COUNT, 0)
                .coerceIn(0, BlockingState.MAX_DAILY_PAUSE_USES)
        } else {
            0
        }
        require(usesToday < BlockingState.MAX_DAILY_PAUSE_USES) {
            "All 4 five-minute breaks for today have been used"
        }

        val pauseUntilWall = nowWall + BlockingState.GENTLE_PAUSE_DURATION_MILLIS
        prefs.edit()
            .putLong(BlockingState.PREF_PAUSE_UNTIL_WALL, pauseUntilWall)
            .putLong(
                BlockingState.PREF_PAUSE_UNTIL_ELAPSED,
                nowElapsed + BlockingState.GENTLE_PAUSE_DURATION_MILLIS,
            )
            .putInt(BlockingState.PREF_DAILY_PAUSE_DAY, dayKey)
            .putInt(BlockingState.PREF_DAILY_PAUSE_COUNT, usesToday + 1)
            .putBoolean(BlockingState.PREF_NATIVE_SERVICE_ACTIVE, false)
            .putBoolean(BlockingState.PREF_DEVICE_LOCK_REQUESTED, false)
            .putLong(BlockingState.PREF_LAST_BLOCKING_TRANSITION, nowWall)
            .also {
                check(it.commit()) { "Could not save the gentle pause" }
            }
        return pauseUntilWall
    }

    fun clearFailedStart() = stop()

    fun status(nowMillis: Long = System.currentTimeMillis()) =
        BlockingState.statusSnapshot(prefs, nowMillis)

    private fun removeLegacyScheduleKeys(editor: SharedPreferences.Editor) {
        editor.remove(BlockingState.PREF_DAILY_SCHEDULE_ENABLED)
            .remove(BlockingState.PREF_DAILY_SCHEDULE_START)
            .remove(BlockingState.PREF_DAILY_SCHEDULE_END)
    }

    private fun SharedPreferences.Editor.removePause() {
        remove(BlockingState.PREF_PAUSE_UNTIL_WALL)
            .remove(BlockingState.PREF_PAUSE_UNTIL_ELAPSED)
    }
}
