package com.antigravity.focusblocker.focus_blocker

import android.annotation.TargetApi
import android.app.AlarmManager
import android.content.SharedPreferences
import android.os.Build
import android.os.SystemClock
import java.util.Calendar
import org.json.JSONArray

/**
 * Native storage keys and session/schedule calculations shared by Android
 * services, receivers and the MethodChannel handler.
 */
object BlockingState {
    const val PREFS_NAME = "com.antigravity.focusblocker.focus_blocker"
    const val MAX_WHOLE_DEVICE_DURATION_MILLIS = 12 * 60 * 60 * 1000L

    const val PREF_BLOCKED_APPS = "blocked_apps_native"
    const val PREF_BLOCK_END_TIME = "block_end_time"
    const val PREF_BLOCK_END_ELAPSED = "block_end_elapsed"
    const val PREF_IS_BLOCKING_ACTIVE = "is_blocking_active"
    const val PREF_WHOLE_DEVICE_MODE = "whole_device_mode"
    const val PREF_DEVICE_LOCK_REQUESTED = "device_lock_requested"
    const val PREF_DAILY_SCHEDULE_ENABLED = "daily_schedule_enabled"
    const val PREF_DAILY_SCHEDULE_START = "daily_schedule_start"
    const val PREF_DAILY_SCHEDULE_END = "daily_schedule_end"
    const val PREF_SCHEDULES_JSON = "scheduled_windows"
    const val PREF_PERMITTED_APPS = "permitted_apps_native"
    const val PREF_NATIVE_SERVICE_ACTIVE = "native_service_active"
    const val PREF_LAST_BLOCKING_TRANSITION = "last_blocking_transition"
    const val PREF_PAUSE_UNTIL_WALL = "pause_until_wall"
    const val PREF_PAUSE_UNTIL_ELAPSED = "pause_until_elapsed"
    const val PREF_DAILY_PAUSE_DAY = "daily_pause_day"
    const val PREF_DAILY_PAUSE_COUNT = "daily_pause_count"
    const val MAX_DAILY_PAUSE_USES = 4
    const val GENTLE_PAUSE_DURATION_MILLIS = 5 * 60 * 1000L

    data class ScheduleEntry(
        val startMinutes: Int,
        val endMinutes: Int,
        val days: Set<Int>,
    )

    fun readSchedules(prefs: SharedPreferences): List<ScheduleEntry> {
        val raw = prefs.getString(PREF_SCHEDULES_JSON, "") ?: ""
        if (raw.isBlank()) return emptyList()
        return parseSchedules(raw)
    }

    fun parseSchedules(raw: String): List<ScheduleEntry> {
        if (raw.isBlank()) return emptyList()
        return try {
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { index ->
                val item = array.optJSONObject(index) ?: return@mapNotNull null
                val start = item.optInt("startMinutes", -1)
                val end = item.optInt("endMinutes", -1)
                val daysArray = item.optJSONArray("days") ?: JSONArray()
                val days = (0 until daysArray.length())
                    .map { daysArray.optInt(it) }
                    .toSet()
                if (start in 0..1439 &&
                    end in 0..1439 &&
                    start != end &&
                    days.isNotEmpty() &&
                    days.all { it in 1..7 }
                ) {
                    ScheduleEntry(start, end, days)
                } else {
                    null
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun migrateLegacySchedules(prefs: SharedPreferences) {
        val hasLegacyState = prefs.contains(PREF_DAILY_SCHEDULE_ENABLED) ||
            prefs.contains(PREF_DAILY_SCHEDULE_START) ||
            prefs.contains(PREF_DAILY_SCHEDULE_END)
        if (!hasLegacyState) return

        val editor = prefs.edit()
        val hasCurrentSchedule = !prefs.getString(PREF_SCHEDULES_JSON, null).isNullOrBlank()
        if (prefs.getBoolean(PREF_DAILY_SCHEDULE_ENABLED, false) && !hasCurrentSchedule) {
            val start = prefs.getInt(PREF_DAILY_SCHEDULE_START, -1)
            val end = prefs.getInt(PREF_DAILY_SCHEDULE_END, -1)
            if (start in 0..1439 && end in 0..1439 && start != end) {
                val days = JSONArray()
                for (day in 1..7) days.put(day)
                val schedule = org.json.JSONObject()
                    .put("startMinutes", start)
                    .put("endMinutes", end)
                    .put("days", days)
                editor.putString(PREF_SCHEDULES_JSON, JSONArray().put(schedule).toString())
            } else {
                editor.putBoolean(PREF_IS_BLOCKING_ACTIVE, false)
                editor.putBoolean(PREF_NATIVE_SERVICE_ACTIVE, false)
            }
        }
        editor.remove(PREF_DAILY_SCHEDULE_ENABLED)
            .remove(PREF_DAILY_SCHEDULE_START)
            .remove(PREF_DAILY_SCHEDULE_END)
        check(editor.commit()) { "Could not migrate legacy schedule preferences" }
    }

    fun isWithinSchedules(
        prefs: SharedPreferences,
        nowMillis: Long = System.currentTimeMillis(),
    ): Boolean = isWithinSchedules(readSchedules(prefs), nowMillis)

    fun isWithinSchedules(
        schedules: List<ScheduleEntry>,
        nowMillis: Long = System.currentTimeMillis(),
    ): Boolean {
        val calendar = Calendar.getInstance().apply { timeInMillis = nowMillis }
        val day = dartWeekday(calendar.get(Calendar.DAY_OF_WEEK))
        val minutes = currentMinutes(nowMillis)
        return isWithinSchedules(schedules, day, minutes)
    }

    fun isWithinSchedules(
        schedules: List<ScheduleEntry>,
        day: Int,
        minutes: Int,
    ): Boolean {
        if (day !in 1..7 || minutes !in 0..1439) return false
        val previousDay = if (day == 1) 7 else day - 1
        return schedules.any { schedule ->
            if (schedule.startMinutes < schedule.endMinutes) {
                day in schedule.days &&
                    minutes >= schedule.startMinutes &&
                    minutes < schedule.endMinutes
            } else {
                (day in schedule.days && minutes >= schedule.startMinutes) ||
                    (previousDay in schedule.days && minutes < schedule.endMinutes)
            }
        }
    }

    fun nextSchedulesBoundary(
        prefs: SharedPreferences,
        nowMillis: Long = System.currentTimeMillis(),
    ): Long {
        val candidates = mutableListOf<Long>()
        val nowCalendar = Calendar.getInstance().apply { timeInMillis = nowMillis }
        for (schedule in readSchedules(prefs)) {
            for (offset in -1..7) {
                val dayCalendar = (nowCalendar.clone() as Calendar).apply {
                    add(Calendar.DAY_OF_YEAR, offset)
                    set(Calendar.HOUR_OF_DAY, 0)
                    set(Calendar.MINUTE, 0)
                    set(Calendar.SECOND, 0)
                    set(Calendar.MILLISECOND, 0)
                }
                if (dartWeekday(dayCalendar.get(Calendar.DAY_OF_WEEK)) !in schedule.days) {
                    continue
                }
                val endDayOffset = if (schedule.endMinutes <= schedule.startMinutes) 1 else 0
                val dayBoundaries = mutableListOf<Pair<Int, Int>>()
                if (offset >= 0) dayBoundaries.add(schedule.startMinutes to 0)
                dayBoundaries.add(schedule.endMinutes to endDayOffset)
                dayBoundaries.forEach { (minutes, dayOffset) ->
                    val boundary = (dayCalendar.clone() as Calendar).apply {
                        add(Calendar.DAY_OF_YEAR, dayOffset)
                        set(Calendar.HOUR_OF_DAY, minutes / 60)
                        set(Calendar.MINUTE, minutes % 60)
                        set(Calendar.SECOND, 0)
                        set(Calendar.MILLISECOND, 0)
                    }.timeInMillis
                    if (boundary > nowMillis) candidates.add(boundary)
                }
            }
        }
        return candidates.minOrNull() ?: nowMillis + 24 * 60 * 60 * 1000L
    }

    /**
     * Next time the given schedule starts after [nowMillis]. Returns a week
     * from now when no start can be found (invalid or empty day selection).
     */
    fun nextScheduleStartMillis(
        schedule: ScheduleEntry,
        nowMillis: Long = System.currentTimeMillis(),
    ): Long {
        val nowCalendar = Calendar.getInstance().apply { timeInMillis = nowMillis }
        for (offset in 0..7) {
            val dayCalendar = (nowCalendar.clone() as Calendar).apply {
                add(Calendar.DAY_OF_YEAR, offset)
                set(Calendar.HOUR_OF_DAY, 0)
                set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }
            if (dartWeekday(dayCalendar.get(Calendar.DAY_OF_WEEK)) !in schedule.days) {
                continue
            }
            val candidate = (dayCalendar.clone() as Calendar).apply {
                set(Calendar.HOUR_OF_DAY, schedule.startMinutes / 60)
                set(Calendar.MINUTE, schedule.startMinutes % 60)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }.timeInMillis
            if (candidate > nowMillis) return candidate
        }
        return nowMillis + 7 * 24 * 60 * 60 * 1000L
    }

    /**
     * True when [schedule] would block at any point between [rangeStartMillis]
     * and [rangeEndMillis]. Used to stop a new schedule from overlapping the
     * remaining time of a one-time session.
     */
    fun scheduleConflictsWithRange(
        schedule: ScheduleEntry,
        rangeStartMillis: Long,
        rangeEndMillis: Long,
    ): Boolean {
        if (rangeEndMillis <= rangeStartMillis) return false
        if (isWithinSchedules(listOf(schedule), rangeStartMillis)) return true
        return nextScheduleStartMillis(schedule, rangeStartMillis) < rangeEndMillis
    }

    fun dartWeekday(androidDay: Int): Int = when (androidDay) {
        Calendar.MONDAY -> 1
        Calendar.TUESDAY -> 2
        Calendar.WEDNESDAY -> 3
        Calendar.THURSDAY -> 4
        Calendar.FRIDAY -> 5
        Calendar.SATURDAY -> 6
        else -> 7
    }

    fun currentMinutes(nowMillis: Long = System.currentTimeMillis()): Int {
        val calendar = Calendar.getInstance().apply { timeInMillis = nowMillis }
        return calendar.get(Calendar.HOUR_OF_DAY) * 60 + calendar.get(Calendar.MINUTE)
    }

    fun isScheduleActive(
        prefs: SharedPreferences,
        nowMillis: Long = System.currentTimeMillis(),
    ): Boolean = isWithinSchedules(readSchedules(prefs), nowMillis)

    fun hasSchedules(prefs: SharedPreferences): Boolean = readSchedules(prefs).isNotEmpty()

    fun nextScheduleBoundary(
        prefs: SharedPreferences,
        nowMillis: Long = System.currentTimeMillis(),
    ): Long = if (readSchedules(prefs).isNotEmpty()) {
        nextSchedulesBoundary(prefs, nowMillis)
    } else {
        nowMillis
    }

    /**
     * Remaining time for a one-shot session. The elapsed-realtime value is the
     * authority while the device has not rebooted; the wall-clock value is the
     * fallback for older state written by previous app versions.
     */
    fun remainingSessionMillis(
        prefs: SharedPreferences,
        nowWall: Long = System.currentTimeMillis(),
        nowElapsed: Long = SystemClock.elapsedRealtime(),
    ): Long {
        val elapsedEnd = prefs.getLong(PREF_BLOCK_END_ELAPSED, 0L)
        if (elapsedEnd > 0L) {
            return (elapsedEnd - nowElapsed).coerceAtLeast(0L)
        }
        val wallEnd = prefs.getLong(PREF_BLOCK_END_TIME, 0L)
        return (wallEnd - nowWall).coerceAtLeast(0L)
    }

    fun pauseRemainingMillis(
        prefs: SharedPreferences,
        nowWall: Long = System.currentTimeMillis(),
        nowElapsed: Long = SystemClock.elapsedRealtime(),
    ): Long = pauseRemainingMillis(
        pauseUntilWall = prefs.getLong(PREF_PAUSE_UNTIL_WALL, 0L),
        pauseUntilElapsed = prefs.getLong(PREF_PAUSE_UNTIL_ELAPSED, 0L),
        nowWall = nowWall,
        nowElapsed = nowElapsed,
    )

    fun pauseRemainingMillis(
        pauseUntilWall: Long,
        pauseUntilElapsed: Long,
        nowWall: Long = System.currentTimeMillis(),
        nowElapsed: Long = SystemClock.elapsedRealtime(),
    ): Long {
        if (pauseUntilElapsed > 0L) {
            val elapsedRemaining = pauseUntilElapsed - nowElapsed
            if (elapsedRemaining <= 0L) return 0L
            if (elapsedRemaining <= GENTLE_PAUSE_DURATION_MILLIS) {
                return elapsedRemaining
            }
        }
        val wallRemaining = pauseUntilWall - nowWall
        return wallRemaining.coerceIn(0L, GENTLE_PAUSE_DURATION_MILLIS)
    }

    fun hasConfiguredSession(
        prefs: SharedPreferences,
        nowWall: Long = System.currentTimeMillis(),
        nowElapsed: Long = SystemClock.elapsedRealtime(),
    ): Boolean = hasSchedules(prefs) ||
        (prefs.getBoolean(PREF_IS_BLOCKING_ACTIVE, false) &&
            remainingSessionMillis(prefs, nowWall, nowElapsed) > 0L)

    fun isPaused(
        prefs: SharedPreferences,
        nowWall: Long = System.currentTimeMillis(),
        nowElapsed: Long = SystemClock.elapsedRealtime(),
    ): Boolean = hasConfiguredSession(prefs, nowWall, nowElapsed) &&
        pauseRemainingMillis(prefs, nowWall, nowElapsed) > 0L

    fun isBlockingNow(
        prefs: SharedPreferences,
        nowWall: Long = System.currentTimeMillis(),
        nowElapsed: Long = SystemClock.elapsedRealtime(),
    ): Boolean {
        if (!hasConfiguredSession(prefs, nowWall, nowElapsed) ||
            isPaused(prefs, nowWall, nowElapsed)
        ) {
            return false
        }
        return hasActiveOneShotSession(prefs, nowWall, nowElapsed) ||
            (hasSchedules(prefs) && isScheduleActive(prefs, nowWall))
    }

    fun nextBlockingBoundary(
        prefs: SharedPreferences,
        nowWall: Long = System.currentTimeMillis(),
        nowElapsed: Long = SystemClock.elapsedRealtime(),
    ): Long {
        if (!hasConfiguredSession(prefs, nowWall, nowElapsed)) return nowWall
        val boundaries = mutableListOf<Long>()
        if (hasActiveOneShotSession(prefs, nowWall, nowElapsed)) {
            boundaries.add(nowWall + remainingSessionMillis(prefs, nowWall, nowElapsed))
        }
        if (hasSchedules(prefs)) {
            boundaries.add(nextScheduleBoundary(prefs, nowWall))
        }
        val sessionBoundary = boundaries.minOrNull() ?: nowWall
        val pauseRemaining = pauseRemainingMillis(prefs, nowWall, nowElapsed)
        return if (pauseRemaining > 0L) {
            minOf(sessionBoundary, nowWall + pauseRemaining)
        } else {
            sessionBoundary
        }
    }

    fun reanchorPauseAfterReboot(
        prefs: SharedPreferences,
        nowWall: Long = System.currentTimeMillis(),
        nowElapsed: Long = SystemClock.elapsedRealtime(),
    ) {
        val remaining = (
            prefs.getLong(PREF_PAUSE_UNTIL_WALL, 0L) - nowWall
        ).coerceIn(0L, GENTLE_PAUSE_DURATION_MILLIS)
        val editor = prefs.edit()
        if (remaining > 0L) {
            editor.putLong(PREF_PAUSE_UNTIL_ELAPSED, nowElapsed + remaining)
        } else {
            editor.remove(PREF_PAUSE_UNTIL_ELAPSED)
                .remove(PREF_PAUSE_UNTIL_WALL)
        }
        check(editor.commit()) { "Could not restore the gentle pause state" }
    }

    fun hasActiveOneShotSession(
        prefs: SharedPreferences,
        nowWall: Long = System.currentTimeMillis(),
        nowElapsed: Long = SystemClock.elapsedRealtime(),
    ): Boolean = prefs.getBoolean(PREF_IS_BLOCKING_ACTIVE, false) &&
        remainingSessionMillis(prefs, nowWall, nowElapsed) > 0L

    /**
     * Drops one-time-only fields once that session has expired but daily
     * schedules remain. Without this a stale whole-device flag would survive
     * into the schedule-only state.
     */
    fun clearExpiredOneShotState(
        prefs: SharedPreferences,
        nowWall: Long = System.currentTimeMillis(),
        nowElapsed: Long = SystemClock.elapsedRealtime(),
    ): Boolean {
        if (!hasSchedules(prefs) ||
            !prefs.getBoolean(PREF_IS_BLOCKING_ACTIVE, false) ||
            hasActiveOneShotSession(prefs, nowWall, nowElapsed) ||
            (!prefs.getBoolean(PREF_WHOLE_DEVICE_MODE, false) &&
                !prefs.getBoolean(PREF_DEVICE_LOCK_REQUESTED, false) &&
                !prefs.contains(PREF_BLOCK_END_TIME) &&
                !prefs.contains(PREF_BLOCK_END_ELAPSED))
        ) {
            return false
        }
        prefs.edit().apply {
            putBoolean(PREF_WHOLE_DEVICE_MODE, false)
            putBoolean(PREF_DEVICE_LOCK_REQUESTED, false)
            remove(PREF_BLOCK_END_TIME)
            remove(PREF_BLOCK_END_ELAPSED)
            apply()
        }
        return true
    }

    fun reanchorSessionAfterReboot(
        prefs: SharedPreferences,
        nowWall: Long = System.currentTimeMillis(),
        nowElapsed: Long = SystemClock.elapsedRealtime(),
    ): Boolean {
        val endWall = prefs.getLong(PREF_BLOCK_END_TIME, 0L)
        val remaining = (endWall - nowWall).coerceAtLeast(0L)
        if (!prefs.getBoolean(PREF_IS_BLOCKING_ACTIVE, false) || remaining == 0L) {
            return false
        }
        prefs.edit()
            .putLong(PREF_BLOCK_END_ELAPSED, nowElapsed + remaining)
            .apply()
        return true
    }

    fun reanchorIfElapsedClockReset(
        prefs: SharedPreferences,
        nowWall: Long = System.currentTimeMillis(),
        nowElapsed: Long = SystemClock.elapsedRealtime(),
        toleranceMillis: Long = 5 * 60 * 1000L,
    ): Boolean {
        if (!prefs.getBoolean(PREF_IS_BLOCKING_ACTIVE, false)) {
            return false
        }
        val elapsedEnd = prefs.getLong(PREF_BLOCK_END_ELAPSED, 0L)
        val wallEnd = prefs.getLong(PREF_BLOCK_END_TIME, 0L)
        if (elapsedEnd <= 0L || wallEnd <= 0L) return false
        val elapsedRemaining = elapsedEnd - nowElapsed
        val wallRemaining = (wallEnd - nowWall).coerceAtLeast(0L)
        return if (elapsedRemaining > wallRemaining + toleranceMillis) {
            reanchorSessionAfterReboot(prefs, nowWall, nowElapsed)
        } else {
            false
        }
    }

    fun canScheduleExactAlarms(
        alarmManager: AlarmManager,
        sdkInt: Int = Build.VERSION.SDK_INT,
    ): Boolean = if (sdkInt < Build.VERSION_CODES.S) {
        true
    } else {
        canScheduleExactAlarmsApi31(alarmManager)
    }

    @TargetApi(Build.VERSION_CODES.S)
    private fun canScheduleExactAlarmsApi31(alarmManager: AlarmManager): Boolean =
        alarmManager.canScheduleExactAlarms()

    fun shouldRelockOnScreenOn(
        prefs: SharedPreferences,
        nowMillis: Long = System.currentTimeMillis(),
        nowElapsed: Long = SystemClock.elapsedRealtime(),
    ): Boolean {
        if (!prefs.getBoolean(PREF_IS_BLOCKING_ACTIVE, false) ||
            !prefs.getBoolean(PREF_WHOLE_DEVICE_MODE, false)
        ) {
            return false
        }
        // Whole-device locking belongs to the one-time session. A daily
        // schedule may coexist with it, but must never keep re-locking the
        // device after the one-time session has ended.
        return hasActiveOneShotSession(prefs, nowMillis, nowElapsed) &&
            isBlockingNow(prefs, nowMillis, nowElapsed)
    }

    fun shouldRelockOnServiceConnected(
        prefs: SharedPreferences,
        nowMillis: Long = System.currentTimeMillis(),
        nowElapsed: Long = SystemClock.elapsedRealtime(),
    ): Boolean = hasActiveOneShotSession(prefs, nowMillis, nowElapsed) &&
        isBlockingNow(prefs, nowMillis, nowElapsed) &&
        (prefs.getBoolean(PREF_DEVICE_LOCK_REQUESTED, false) ||
            shouldRelockOnScreenOn(prefs, nowMillis, nowElapsed))

    fun shouldBlockPackage(
        packageName: String,
        blockedApps: Set<String>,
        wholeDevice: Boolean,
        allowedPackages: Set<String>,
    ): Boolean = packageName !in allowedPackages &&
        (wholeDevice || packageName in blockedApps)

    fun withUserPermittedApps(
        prefs: SharedPreferences,
        allowedPackages: Set<String>,
    ): Set<String> = allowedPackages +
        (prefs.getStringSet(PREF_PERMITTED_APPS, emptySet())?.toSet() ?: emptySet())

    fun schedulesOverlap(schedules: List<ScheduleEntry>): Boolean {
        val intervals = schedules.flatMap { schedule ->
            schedule.days.map { day ->
                val start = (day - 1) * 1440 + schedule.startMinutes
                val end = (day - 1) * 1440 + schedule.endMinutes
                start to if (end > start) end else end + 1440
            }
        }
        val weekMinutes = 7 * 1440
        return intervals.indices.any { firstIndex ->
            ((firstIndex + 1) until intervals.size).any { secondIndex ->
                val first = intervals[firstIndex]
                val second = intervals[secondIndex]
                listOf(-weekMinutes, 0, weekMinutes).any { weekOffset ->
                    first.first < second.second + weekOffset &&
                        second.first + weekOffset < first.second
                }
            }
        }
    }

    fun isSessionActive(prefs: SharedPreferences): Boolean = isBlockingNow(prefs)

    fun localDayKey(nowMillis: Long): Int {
        val calendar = Calendar.getInstance().apply { timeInMillis = nowMillis }
        return calendar.get(Calendar.YEAR) * 10_000 +
            (calendar.get(Calendar.MONTH) + 1) * 100 +
            calendar.get(Calendar.DAY_OF_MONTH)
    }

    fun pauseUsesRemaining(
        prefs: SharedPreferences,
        nowMillis: Long = System.currentTimeMillis(),
    ): Int {
        val usesToday = if (
            prefs.getInt(PREF_DAILY_PAUSE_DAY, 0) == localDayKey(nowMillis)
        ) {
            prefs.getInt(PREF_DAILY_PAUSE_COUNT, 0)
                .coerceIn(0, MAX_DAILY_PAUSE_USES)
        } else {
            0
        }
        return MAX_DAILY_PAUSE_USES - usesToday
    }

    fun statusSnapshot(
        prefs: SharedPreferences,
        nowMillis: Long = System.currentTimeMillis(),
        nowElapsed: Long = SystemClock.elapsedRealtime(),
    ): Map<String, Any> {
        val blockedApps = prefs.getStringSet(PREF_BLOCKED_APPS, emptySet())
            ?.toList() ?: emptyList()
        val permittedApps = prefs.getStringSet(PREF_PERMITTED_APPS, emptySet())
            ?.toList() ?: emptyList()

        val schedules = readSchedules(prefs)
        val scheduleEnabled = schedules.isNotEmpty()
        val sessionConfigured = hasConfiguredSession(prefs, nowMillis, nowElapsed)
        val oneTimeActive = hasActiveOneShotSession(prefs, nowMillis, nowElapsed)
        val pauseRemaining = pauseRemainingMillis(prefs, nowMillis, nowElapsed)
        val isPaused = sessionConfigured && pauseRemaining > 0L
        val isActive = isBlockingNow(prefs, nowMillis, nowElapsed)
        val boundary = if (sessionConfigured) {
            nextBlockingBoundary(prefs, nowMillis, nowElapsed)
        } else {
            0L
        }
        val timeLeft = when {
            scheduleEnabled -> (boundary - nowMillis).coerceAtLeast(0L)
            isPaused -> minOf(
                remainingSessionMillis(prefs, nowMillis, nowElapsed),
                pauseRemaining,
            )
            isActive -> remainingSessionMillis(prefs, nowMillis, nowElapsed)
            else -> 0L
        }
        val scheduleMaps = schedules.map { schedule ->
            mapOf(
                "startMinutes" to schedule.startMinutes,
                "endMinutes" to schedule.endMinutes,
                "days" to schedule.days.toList().sorted(),
            )
        }

        return mapOf(
            "isActive" to isActive,
            "timeLeftMillis" to timeLeft,
            "endTimeMillis" to when {
                oneTimeActive -> prefs.getLong(PREF_BLOCK_END_TIME, 0L)
                scheduleEnabled -> boundary
                else -> prefs.getLong(PREF_BLOCK_END_TIME, 0L)
            },
            "oneTimeActive" to oneTimeActive,
            "oneTimeEndTimeMillis" to prefs.getLong(PREF_BLOCK_END_TIME, 0L),
            "blockedApps" to blockedApps,
            // Whole-device mode only applies to a one-time session. Once that
            // expires, remaining schedules block selected apps only.
            "wholeDevice" to (
                oneTimeActive &&
                    prefs.getBoolean(PREF_WHOLE_DEVICE_MODE, false)
                ),
            "scheduleEnabled" to scheduleEnabled,
            "nextBoundaryMillis" to boundary,
            "sessionConfigured" to sessionConfigured,
            "isPaused" to isPaused,
            "pauseUsesRemaining" to pauseUsesRemaining(prefs, nowMillis),
            "pauseUntilMillis" to if (isPaused) {
                nowMillis + pauseRemaining
            } else {
                0L
            },
            "schedules" to scheduleMaps,
            "permittedApps" to permittedApps,
            "nativeServiceActive" to prefs.getBoolean(PREF_NATIVE_SERVICE_ACTIVE, false),
            "lastTransitionMillis" to prefs.getLong(PREF_LAST_BLOCKING_TRANSITION, 0L),
        )
    }
}
