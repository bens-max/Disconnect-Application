package com.antigravity.focusblocker.focus_blocker

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.Calendar
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BlockingStateTest {

    private fun preferences() =
        InstrumentationRegistry.getInstrumentation()
            .targetContext
            .getSharedPreferences("blocking_test_${UUID.randomUUID()}", Context.MODE_PRIVATE)

    @Test
    fun expiredOneShotSessionIsNotReportedActive() {
        val nowWall = System.currentTimeMillis()
        val nowElapsed = SystemClock.elapsedRealtime()
        val prefs = preferences()
        SessionRepository(prefs).startOneShot(
            blockedApps = listOf("com.example.blocked"),
            endTimeMillis = nowWall + 60_000L,
            wholeDevice = false,
        )

        val status = BlockingState.statusSnapshot(
            prefs,
            nowMillis = nowWall + 60_001L,
            nowElapsed = nowElapsed + 60_001L,
        )

        assertEquals(false, status["isActive"])
    }

    @Test
    fun rebootReanchorsTheSessionToItsWallClockExpiry() {
        val nowWall = System.currentTimeMillis()
        val prefs = preferences()
        SessionRepository(prefs).startOneShot(
            blockedApps = listOf("com.example.blocked"),
            endTimeMillis = nowWall + 120_000L,
            wholeDevice = false,
        )

        assertTrue(
            BlockingState.reanchorSessionAfterReboot(
                prefs,
                nowWall = nowWall + 30_000L,
                nowElapsed = 100L,
            ),
        )
        assertEquals(
            90_000L,
            BlockingState.remainingSessionMillis(
                prefs,
                nowWall = nowWall + 30_000L,
                nowElapsed = 100L,
            ),
        )
        assertFalse(
            BlockingState.reanchorSessionAfterReboot(
                prefs,
                nowWall = nowWall + 120_001L,
                nowElapsed = 100L,
            ),
        )
    }

    @Test
    fun fiveMinutePauseSuppressesBlockingAndWholeDeviceRelockThenResumes() {
        val prefs = preferences()
        val repository = SessionRepository(prefs)
        repository.startOneShot(
            blockedApps = emptyList(),
            endTimeMillis = System.currentTimeMillis() + 60 * 60 * 1000L,
            wholeDevice = true,
        )
        val nowWall = System.currentTimeMillis()
        val nowElapsed = SystemClock.elapsedRealtime()

        repository.pauseForFiveMinutes(nowWall, nowElapsed)

        assertFalse(BlockingState.isBlockingNow(prefs, nowWall, nowElapsed))
        assertFalse(
            BlockingState.shouldRelockOnScreenOn(prefs, nowWall, nowElapsed),
        )
        assertFalse(
            BlockingState.shouldRelockOnServiceConnected(prefs, nowWall, nowElapsed),
        )
        assertTrue(
            BlockingState.isBlockingNow(
                prefs,
                nowWall + BlockingState.GENTLE_PAUSE_DURATION_MILLIS,
                nowElapsed + BlockingState.GENTLE_PAUSE_DURATION_MILLIS,
            ),
        )
        assertTrue(
            BlockingState.shouldRelockOnScreenOn(
                prefs,
                nowWall + BlockingState.GENTLE_PAUSE_DURATION_MILLIS,
                nowElapsed + BlockingState.GENTLE_PAUSE_DURATION_MILLIS,
            ),
        )
    }

    @Test
    fun fiveMinutePauseTemporarilyDisablesAnActiveSchedule() {
        val nowWall = System.currentTimeMillis()
        val calendar = Calendar.getInstance().apply { timeInMillis = nowWall }
        val startMinute = calendar.get(Calendar.HOUR_OF_DAY) * 60 +
            calendar.get(Calendar.MINUTE)
        val schedule = JSONArray().put(
            JSONObject()
                .put("startMinutes", startMinute)
                .put("endMinutes", (startMinute + 20) % (24 * 60))
                .put(
                    "days",
                    JSONArray().put(
                        BlockingState.dartWeekday(calendar.get(Calendar.DAY_OF_WEEK)),
                    ),
                ),
        )
        val prefs = preferences()
        val repository = SessionRepository(prefs)
        repository.startSchedules(listOf("com.example.blocked"), schedule.toString())
        val pauseWall = System.currentTimeMillis()
        val pauseElapsed = SystemClock.elapsedRealtime()

        assertTrue(BlockingState.isBlockingNow(prefs, pauseWall, pauseElapsed))
        repository.pauseForFiveMinutes(pauseWall, pauseElapsed)

        assertFalse(BlockingState.isBlockingNow(prefs, pauseWall, pauseElapsed))
        assertTrue(
            BlockingState.statusSnapshot(prefs, pauseWall, pauseElapsed)
                .getValue("isPaused") as Boolean,
        )
        assertTrue(
            BlockingState.isBlockingNow(
                prefs,
                pauseWall + BlockingState.GENTLE_PAUSE_DURATION_MILLIS,
                pauseElapsed + BlockingState.GENTLE_PAUSE_DURATION_MILLIS,
            ),
        )
    }

    @Test
    fun sessionExpiryDuringPauseDoesNotLeaveAConfiguredSession() {
        val prefs = preferences()
        val repository = SessionRepository(prefs)
        val nowWall = System.currentTimeMillis()
        repository.startOneShot(
            blockedApps = emptyList(),
            endTimeMillis = nowWall + 60_000L,
            wholeDevice = false,
        )
        val sessionNowWall = System.currentTimeMillis()
        val sessionNowElapsed = SystemClock.elapsedRealtime()
        repository.pauseForFiveMinutes(sessionNowWall, sessionNowElapsed)

        val afterExpiryWall = sessionNowWall + 60_001L
        val afterExpiryElapsed = sessionNowElapsed + 60_001L
        assertFalse(BlockingState.isBlockingNow(prefs, afterExpiryWall, afterExpiryElapsed))
        assertFalse(
            BlockingState.statusSnapshot(prefs, afterExpiryWall, afterExpiryElapsed)
                .getValue("sessionConfigured") as Boolean,
        )
    }

    @Test
    fun rebootRestoresOnlyTheRemainingPauseDuration() {
        val prefs = preferences()
        val nowWall = System.currentTimeMillis()
        prefs.edit()
            .putLong(
                BlockingState.PREF_PAUSE_UNTIL_WALL,
                nowWall + 2 * 60 * 1000L,
            )
            .putLong(BlockingState.PREF_PAUSE_UNTIL_ELAPSED, 9_000_000L)
            .apply()

        BlockingState.reanchorPauseAfterReboot(prefs, nowWall, 1_000L)

        assertEquals(
            2 * 60 * 1000L,
            BlockingState.pauseRemainingMillis(
                prefs,
                nowWall,
                1_000L,
            ),
        )
        assertEquals(
            121_000L,
            prefs.getLong(BlockingState.PREF_PAUSE_UNTIL_ELAPSED, 0L),
        )
    }

    @Test
    fun fiveMinutePauseIsLimitedAcrossSessionsAndResetsOnTheNextLocalDay() {
        val prefs = preferences()
        val repository = SessionRepository(prefs)
        val nowWall = System.currentTimeMillis()
        val nowElapsed = SystemClock.elapsedRealtime()

        repeat(BlockingState.MAX_DAILY_PAUSE_USES) {
            repository.stop()
            repository.startOneShot(
                blockedApps = listOf("com.example.blocked"),
                endTimeMillis = System.currentTimeMillis() + 60 * 60 * 1000L,
                wholeDevice = false,
            )
            repository.pauseForFiveMinutes(nowWall, nowElapsed)
        }

        assertEquals(0, BlockingState.pauseUsesRemaining(prefs, nowWall))
        repository.stop()
        repository.startOneShot(
            blockedApps = listOf("com.example.blocked"),
            endTimeMillis = System.currentTimeMillis() + 60 * 60 * 1000L,
            wholeDevice = false,
        )
        try {
            repository.pauseForFiveMinutes(nowWall, nowElapsed)
            fail("A fifth pause should be rejected across sessions")
        } catch (expected: IllegalArgumentException) {
            assertEquals(
                "All 4 five-minute breaks for today have been used",
                expected.message,
            )
        }

        val nextDay = Calendar.getInstance().apply {
            timeInMillis = nowWall
            add(Calendar.DAY_OF_YEAR, 1)
        }
        assertEquals(4, BlockingState.pauseUsesRemaining(prefs, nextDay.timeInMillis))
    }

    @Test
    fun activeSessionCannotRemoveBlockedAppsButCanAddThem() {
        val prefs = preferences()
        val repository = SessionRepository(prefs)
        repository.startOneShot(
            blockedApps = listOf("com.example.original"),
            endTimeMillis = System.currentTimeMillis() + 60 * 60 * 1000L,
            wholeDevice = false,
        )

        assertTrue(
            repository.updateBlockedApps(
                listOf("com.example.original", "com.example.added"),
            ),
        )
        assertEquals(
            setOf("com.example.original", "com.example.added"),
            prefs.getStringSet(BlockingState.PREF_BLOCKED_APPS, emptySet()),
        )

        try {
            repository.updateBlockedApps(listOf("com.example.added"))
            fail("An active session must not allow removal of an already blocked app")
        } catch (expected: IllegalArgumentException) {
            assertEquals(
                "Cannot remove apps while blocking is active",
                expected.message,
            )
        }
    }

    @Test
    fun pausedOrFinishedSessionAllowsBlockedAppsToBeRemoved() {
        val prefs = preferences()
        val repository = SessionRepository(prefs)
        val nowWall = System.currentTimeMillis()
        val nowElapsed = SystemClock.elapsedRealtime()
        repository.startOneShot(
            blockedApps = listOf("com.example.original"),
            endTimeMillis = nowWall + 60 * 60 * 1000L,
            wholeDevice = false,
        )
        repository.pauseForFiveMinutes(nowWall, nowElapsed)

        assertTrue(repository.updateBlockedApps(emptyList()))
        assertTrue(
            prefs.getStringSet(BlockingState.PREF_BLOCKED_APPS, emptySet()).isNullOrEmpty(),
        )
    }

    @Test
    fun boundaryReconciliationCleansExpiredOneShotWithoutStartingService() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val prefs = preferences()
        SessionRepository(prefs).startOneShot(
            blockedApps = listOf("com.example.blocked"),
            endTimeMillis = System.currentTimeMillis() - 1L,
            wholeDevice = false,
        )

        assertTrue(BoundaryReceiver.reconcile(context, prefs))

        assertFalse(prefs.getBoolean(BlockingState.PREF_IS_BLOCKING_ACTIVE, true))
        assertFalse(prefs.contains(BlockingState.PREF_BLOCK_END_TIME))
        assertFalse(prefs.getBoolean(BlockingState.PREF_NATIVE_SERVICE_ACTIVE, true))
    }

    @Test
    fun boundaryReconciliationKeepsInactiveSchedulesWithoutStartingService() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val prefs = preferences()
        val now = Calendar.getInstance()
        val start = (now.get(Calendar.HOUR_OF_DAY) * 60 +
            now.get(Calendar.MINUTE) + 180) % (24 * 60)
        val schedule = JSONArray().put(
            JSONObject()
                .put("startMinutes", start)
                .put("endMinutes", (start + 60) % (24 * 60))
                .put("days", JSONArray((1..7).toList())),
        )
        SessionRepository(prefs).startSchedules(
            listOf("com.example.blocked"),
            schedule.toString(),
        )

        try {
            assertTrue(BoundaryReceiver.reconcile(context, prefs))
            assertTrue(BlockingState.hasSchedules(prefs))
            assertFalse(
                prefs.getBoolean(BlockingState.PREF_NATIVE_SERVICE_ACTIVE, true),
            )
        } finally {
            val alarmManager = context.getSystemService(
                Context.ALARM_SERVICE,
            ) as AlarmManager
            alarmManager.cancel(BoundaryReceiver.reconciliationPendingIntent(context))
        }
    }

    @Test
    fun appResumeReanchorsSessionWhenElapsedClockWasReset() {
        val prefs = preferences()
        prefs.edit()
            .putBoolean(BlockingState.PREF_IS_BLOCKING_ACTIVE, true)
            .putLong(BlockingState.PREF_BLOCK_END_TIME, 2_000_000L)
            .putLong(BlockingState.PREF_BLOCK_END_ELAPSED, 9_000_000L)
            .apply()

        assertTrue(
            BlockingState.reanchorIfElapsedClockReset(
                prefs,
                nowWall = 1_000_000L,
                nowElapsed = 1_000L,
            ),
        )
        assertEquals(1_001_000L, prefs.getLong(BlockingState.PREF_BLOCK_END_ELAPSED, 0L))
        assertEquals(
            1_000_000L,
            BlockingState.remainingSessionMillis(
                prefs,
                nowWall = 1_000_000L,
                nowElapsed = 1_000L,
            ),
        )
    }

    @Test
    fun overnightScheduleUsesItsStartingWeekdayAndEndsAtMidnightBoundary() {
        val prefs = preferences()
        val schedules = JSONArray().put(
            JSONObject()
                .put("startMinutes", 22 * 60)
                .put("endMinutes", 6 * 60)
                .put("days", JSONArray().put(Calendar.MONDAY - 1)),
        )
        prefs.edit()
            .putString(BlockingState.PREF_SCHEDULES_JSON, schedules.toString())
            .apply()

        val mondayLate = localDateTime(2026, Calendar.JANUARY, 5, 23, 30)
        val tuesdayEarly = localDateTime(2026, Calendar.JANUARY, 6, 1, 0)
        val tuesdayEnd = localDateTime(2026, Calendar.JANUARY, 6, 6, 0)

        assertTrue(BlockingState.isWithinSchedules(prefs, mondayLate))
        assertTrue(BlockingState.isWithinSchedules(prefs, tuesdayEarly))
        assertFalse(BlockingState.isWithinSchedules(prefs, tuesdayEnd))
        assertEquals(
            tuesdayEnd,
            BlockingState.nextSchedulesBoundary(prefs, mondayLate),
        )
        assertEquals(
            tuesdayEnd,
            BlockingState.nextSchedulesBoundary(prefs, tuesdayEarly),
        )
    }

    @Test
    fun multipleScheduleWindowsBlockOnlyOnTheirSelectedDaysAndTimes() {
        val prefs = preferences()
        val schedules = JSONArray()
            .put(
                JSONObject()
                    .put("startMinutes", 8 * 60)
                    .put("endMinutes", 9 * 60)
                    .put("days", JSONArray().put(1)),
            )
            .put(
                JSONObject()
                    .put("startMinutes", 14 * 60)
                    .put("endMinutes", 15 * 60)
                    .put("days", JSONArray().put(2)),
            )
        prefs.edit()
            .putString(BlockingState.PREF_SCHEDULES_JSON, schedules.toString())
            .apply()

        assertTrue(
            BlockingState.isWithinSchedules(
                prefs,
                localDateTime(2026, Calendar.JANUARY, 5, 8, 30),
            ),
        )
        assertFalse(
            BlockingState.isWithinSchedules(
                prefs,
                localDateTime(2026, Calendar.JANUARY, 5, 14, 30),
            ),
        )
        assertTrue(
            BlockingState.isWithinSchedules(
                prefs,
                localDateTime(2026, Calendar.JANUARY, 6, 14, 30),
            ),
        )
        assertFalse(
            BlockingState.isWithinSchedules(
                prefs,
                localDateTime(2026, Calendar.JANUARY, 6, 8, 30),
            ),
        )
    }

    @Test
    fun legacyDailyWindowMigratesToSevenNativeScheduleDays() {
        val prefs = preferences()
        prefs.edit()
            .putBoolean(BlockingState.PREF_IS_BLOCKING_ACTIVE, true)
            .putBoolean(BlockingState.PREF_DAILY_SCHEDULE_ENABLED, true)
            .putInt(BlockingState.PREF_DAILY_SCHEDULE_START, 22 * 60)
            .putInt(BlockingState.PREF_DAILY_SCHEDULE_END, 6 * 60)
            .apply()

        BlockingState.migrateLegacySchedules(prefs)

        val migrated = BlockingState.readSchedules(prefs).single()
        assertEquals(22 * 60, migrated.startMinutes)
        assertEquals(6 * 60, migrated.endMinutes)
        assertEquals((1..7).toSet(), migrated.days)
        assertFalse(prefs.contains(BlockingState.PREF_DAILY_SCHEDULE_ENABLED))
        assertFalse(prefs.contains(BlockingState.PREF_DAILY_SCHEDULE_START))
        assertFalse(prefs.contains(BlockingState.PREF_DAILY_SCHEDULE_END))
    }

    @Test
    fun invalidLegacyZeroToZeroScheduleDoesNotBecomeAllDay() {
        val prefs = preferences()
        prefs.edit()
            .putBoolean(BlockingState.PREF_IS_BLOCKING_ACTIVE, true)
            .putBoolean(BlockingState.PREF_DAILY_SCHEDULE_ENABLED, true)
            .putInt(BlockingState.PREF_DAILY_SCHEDULE_START, 0)
            .putInt(BlockingState.PREF_DAILY_SCHEDULE_END, 0)
            .apply()

        BlockingState.migrateLegacySchedules(prefs)

        assertFalse(BlockingState.hasSchedules(prefs))
        assertFalse(BlockingState.statusSnapshot(prefs)["scheduleEnabled"] as Boolean)
        assertFalse(prefs.getBoolean(BlockingState.PREF_IS_BLOCKING_ACTIVE, false))
    }

    @Test
    fun sessionRemovalClearsEverySavedSchedule() {
        val prefs = preferences()
        val schedules = JSONArray()
            .put(
                JSONObject()
                    .put("startMinutes", 9 * 60)
                    .put("endMinutes", 10 * 60)
                    .put("days", JSONArray().put(1)),
            )
            .put(
                JSONObject()
                    .put("startMinutes", 13 * 60)
                    .put("endMinutes", 14 * 60)
                    .put("days", JSONArray().put(3)),
            )
        val repository = SessionRepository(prefs)
        repository.startSchedules(listOf("com.example.blocked"), schedules.toString())
        assertEquals(2, BlockingState.readSchedules(prefs).size)

        repository.stop()

        assertTrue(BlockingState.readSchedules(prefs).isEmpty())
        assertEquals(
            setOf("com.example.blocked"),
            prefs.getStringSet(BlockingState.PREF_BLOCKED_APPS, emptySet()),
        )
        assertFalse(prefs.getBoolean(BlockingState.PREF_NATIVE_SERVICE_ACTIVE, false))
    }

    @Test
    fun exactAlarmPermissionStateMatchesAndroidAlarmManager() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager

        assertEquals(
            Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
                alarmManager.canScheduleExactAlarms(),
            BlockingState.canScheduleExactAlarms(alarmManager),
        )
    }

    @Test
    fun boundaryAlarmCanBeScheduledAndCancelledWithTheAvailableAlarmMode() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val requestCode = UUID.randomUUID().hashCode()
        val pendingIntent = PendingIntent.getBroadcast(
            context,
            requestCode,
            Intent(context, BoundaryReceiver::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        try {
            val triggerAtMillis = System.currentTimeMillis() + 60_000L
            if (BlockingState.canScheduleExactAlarms(alarmManager)) {
                alarmManager.setExactAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP,
                    triggerAtMillis,
                    pendingIntent,
                )
            } else {
                alarmManager.setAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP,
                    triggerAtMillis,
                    pendingIntent,
                )
            }
        } finally {
            alarmManager.cancel(pendingIntent)
            pendingIntent.cancel()
        }
    }

    @Test
    fun wholeDeviceModeRelocksUnlessThePackageIsAllowlisted() {
        val prefs = preferences()
        val repository = SessionRepository(prefs)
        repository.startOneShot(
            blockedApps = emptyList(),
            endTimeMillis = System.currentTimeMillis() + 60_000L,
            wholeDevice = true,
        )

        assertTrue(BlockingState.shouldRelockOnScreenOn(prefs))
        assertFalse(
            BlockingState.shouldBlockPackage(
                packageName = "com.android.dialer",
                blockedApps = emptySet(),
                wholeDevice = true,
                allowedPackages = setOf("com.android.dialer"),
            ),
        )
        assertTrue(
            BlockingState.shouldBlockPackage(
                packageName = "com.example.other",
                blockedApps = emptySet(),
                wholeDevice = true,
                allowedPackages = setOf("com.android.dialer"),
            ),
        )

        prefs.edit()
            .putLong(
                BlockingState.PREF_BLOCK_END_ELAPSED,
                SystemClock.elapsedRealtime() - 1L,
            )
            .apply()
        assertFalse(BlockingState.shouldRelockOnScreenOn(prefs))
    }

    @Test
    fun userPermittedAppsAreExemptFromWholeDeviceBlocking() {
        val prefs = preferences()
        prefs.edit()
            .putStringSet(
                BlockingState.PREF_PERMITTED_APPS,
                setOf("com.example.essential"),
            )
            .apply()
        val allowedPackages = BlockingState.withUserPermittedApps(
            prefs,
            setOf("com.android.settings"),
        )

        assertFalse(
            BlockingState.shouldBlockPackage(
                packageName = "com.example.essential",
                blockedApps = emptySet(),
                wholeDevice = true,
                allowedPackages = allowedPackages,
            ),
        )
        assertTrue(
            BlockingState.shouldBlockPackage(
                packageName = "com.example.other",
                blockedApps = emptySet(),
                wholeDevice = true,
                allowedPackages = allowedPackages,
            ),
        )
    }

    @Test
    fun accessibilityServiceReconnectRelocksAnActiveWholeDeviceSession() {
        val prefs = preferences()
        SessionRepository(prefs).startOneShot(
            blockedApps = emptyList(),
            endTimeMillis = System.currentTimeMillis() + 60_000L,
            wholeDevice = true,
        )

        assertTrue(BlockingState.shouldRelockOnServiceConnected(prefs))

        prefs.edit()
            .putLong(
                BlockingState.PREF_BLOCK_END_ELAPSED,
                SystemClock.elapsedRealtime() - 1L,
            )
            .apply()
        assertFalse(BlockingState.shouldRelockOnServiceConnected(prefs))
    }

    @Test
    fun wholeDeviceSessionsCannotExceedTwelveHours() {
        val repository = SessionRepository(preferences())
        val now = System.currentTimeMillis()

        try {
            repository.startOneShot(
                blockedApps = emptyList(),
                endTimeMillis = now + BlockingState.MAX_WHOLE_DEVICE_DURATION_MILLIS + 1,
                wholeDevice = true,
            )
            throw AssertionError("Expected whole-device duration validation to fail")
        } catch (_: IllegalArgumentException) {
            // Expected: native state must enforce the same limit as the UI.
        }
    }

    @Test
    fun savingScheduleAfterTheOneTimeEndPreservesRunningOneShot() {
        val prefs = preferences()
        val repository = SessionRepository(prefs)
        val now = System.currentTimeMillis()
        repository.startOneShot(
            blockedApps = listOf("com.example.blocked"),
            endTimeMillis = now + 2 * 60 * 60 * 1000L,
            wholeDevice = false,
        )
        val startCalendar = Calendar.getInstance().apply {
            timeInMillis = now
            add(Calendar.HOUR_OF_DAY, 3)
        }
        val start = startCalendar.get(Calendar.HOUR_OF_DAY) * 60 +
            startCalendar.get(Calendar.MINUTE)

        repository.startSchedules(
            blockedApps = listOf("com.example.blocked"),
            schedulesJson = scheduleJson(
                start,
                (start + 60) % (24 * 60),
                BlockingState.dartWeekday(startCalendar.get(Calendar.DAY_OF_WEEK)),
            ),
        )

        assertTrue(BlockingState.hasSchedules(prefs))
        assertTrue(BlockingState.hasActiveOneShotSession(prefs))
        assertTrue(BlockingState.isBlockingNow(prefs))
        assertTrue(
            BlockingState.statusSnapshot(prefs).getValue("oneTimeActive") as Boolean,
        )
    }

    @Test
    fun scheduleStartingBeforeTheRunningOneTimeEndsIsRejected() {
        val prefs = preferences()
        val repository = SessionRepository(prefs)
        val now = System.currentTimeMillis()
        repository.startOneShot(
            blockedApps = listOf("com.example.blocked"),
            endTimeMillis = now + 2 * 60 * 60 * 1000L,
            wholeDevice = false,
        )
        val startCalendar = Calendar.getInstance().apply {
            timeInMillis = now
            add(Calendar.HOUR_OF_DAY, 1)
        }
        val start = startCalendar.get(Calendar.HOUR_OF_DAY) * 60 +
            startCalendar.get(Calendar.MINUTE)

        try {
            repository.startSchedules(
                blockedApps = listOf("com.example.blocked"),
                schedulesJson = scheduleJson(
                    start,
                    (start + 60) % (24 * 60),
                    BlockingState.dartWeekday(startCalendar.get(Calendar.DAY_OF_WEEK)),
                ),
            )
            fail("A schedule that starts before the one-time session ends must be rejected")
        } catch (expected: IllegalArgumentException) {
            assertEquals(
                "A schedule cannot start before the current one-time session ends",
                expected.message,
            )
        }
        assertFalse(BlockingState.hasSchedules(prefs))
        assertTrue(BlockingState.hasActiveOneShotSession(prefs))
    }

    @Test
    fun removingSchedulesKeepsTheRunningOneTimeSession() {
        val prefs = preferences()
        val repository = SessionRepository(prefs)
        val now = System.currentTimeMillis()
        repository.startOneShot(
            blockedApps = listOf("com.example.blocked"),
            endTimeMillis = now + 2 * 60 * 60 * 1000L,
            wholeDevice = false,
        )
        val startCalendar = Calendar.getInstance().apply {
            timeInMillis = now
            add(Calendar.HOUR_OF_DAY, 3)
        }
        val start = startCalendar.get(Calendar.HOUR_OF_DAY) * 60 +
            startCalendar.get(Calendar.MINUTE)
        repository.startSchedules(
            blockedApps = listOf("com.example.blocked"),
            schedulesJson = scheduleJson(
                start,
                (start + 60) % (24 * 60),
                BlockingState.dartWeekday(startCalendar.get(Calendar.DAY_OF_WEEK)),
            ),
        )

        assertTrue(repository.stopSchedules())

        assertFalse(BlockingState.hasSchedules(prefs))
        assertTrue(BlockingState.hasActiveOneShotSession(prefs))
        assertTrue(BlockingState.isBlockingNow(prefs))
    }

    @Test
    fun oneShotCannotStartWhileSchedulesAreConfigured() {
        val prefs = preferences()
        val repository = SessionRepository(prefs)
        val start = (BlockingState.currentMinutes() + 60) % (24 * 60)
        repository.startSchedules(
            blockedApps = listOf("com.example.blocked"),
            schedulesJson = scheduleJson(start, (start + 60) % (24 * 60), 1),
        )

        try {
            repository.startOneShot(
                blockedApps = listOf("com.example.blocked"),
                endTimeMillis = System.currentTimeMillis() + 60 * 60 * 1000L,
                wholeDevice = false,
            )
            fail("A one-time session must not start while a schedule is configured")
        } catch (expected: IllegalArgumentException) {
            assertEquals(
                "Only one blocking session can be configured at a time",
                expected.message,
            )
        }
    }

    private fun scheduleJson(startMinutes: Int, endMinutes: Int, day: Int): String =
        JSONArray().put(
            JSONObject()
                .put("startMinutes", startMinutes)
                .put("endMinutes", endMinutes)
                .put("days", JSONArray().put(day)),
        ).toString()

    private fun localDateTime(
        year: Int,
        month: Int,
        day: Int,
        hour: Int,
        minute: Int,
    ): Long = Calendar.getInstance().apply {
        set(Calendar.YEAR, year)
        set(Calendar.MONTH, month)
        set(Calendar.DAY_OF_MONTH, day)
        set(Calendar.HOUR_OF_DAY, hour)
        set(Calendar.MINUTE, minute)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis
}
