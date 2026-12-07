package com.antigravity.focusblocker.focus_blocker

import android.Manifest
import android.accessibilityservice.AccessibilityServiceInfo
import android.app.ActivityManager
import android.app.AlarmManager
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import androidx.core.app.NotificationManagerCompat
import io.flutter.embedding.android.FlutterActivity
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.MethodChannel
import org.json.JSONArray
import org.json.JSONObject

class MainActivity : FlutterActivity() {
    private val nativeChannel = "com.disconnect/native"
    private lateinit var sharedPreferences: SharedPreferences
    private lateinit var sessionRepository: SessionRepository
    private var pendingNotificationPermissionResult: MethodChannel.Result? = null

    override fun configureFlutterEngine(flutterEngine: FlutterEngine) {
        super.configureFlutterEngine(flutterEngine)
        sharedPreferences = getSharedPreferences(BlockingState.PREFS_NAME, MODE_PRIVATE)
        sessionRepository = SessionRepository(this)

        MethodChannel(flutterEngine.dartExecutor.binaryMessenger, nativeChannel)
            .setMethodCallHandler { call, result ->
                when (call.method) {
                    "initialize" -> result.success(true)
                    "isAccessibilityServiceEnabled" ->
                        result.success(isAccessibilityServiceEnabled())
                    "openAccessibilitySettings" -> {
                        startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                        result.success(true)
                    }
                    "isNotificationPermissionEnabled" ->
                        result.success(isNotificationEnabled())
                    "requestNotificationPermission" ->
                        requestNotificationPermission(result)
                    "openNotificationSettings" -> {
                        openNotificationSettings()
                        result.success(true)
                    }
                    "isBatteryOptimizationIgnored" -> {
                        val powerManager =
                            getSystemService(POWER_SERVICE) as android.os.PowerManager
                        result.success(powerManager.isIgnoringBatteryOptimizations(packageName))
                    }
                    "openBatteryOptimizationSettings" -> {
                        startActivity(
                            Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
                        )
                        result.success(true)
                    }
                    "isExactAlarmPermissionEnabled" ->
                        result.success(canScheduleExactAlarms())
                    "openExactAlarmSettings" -> {
                        openExactAlarmSettings()
                        result.success(true)
                    }
                    "getPermittedApps" -> result.success(
                        sharedPreferences.getStringSet(
                            BlockingState.PREF_PERMITTED_APPS,
                            emptySet<String>(),
                        )?.toList() ?: emptyList<String>(),
                    )
                    "savePermittedApps" -> {
                        val apps = call.argument<List<String>>("packageNames") ?: emptyList()
                        result.success(
                            sharedPreferences.edit()
                                .putStringSet(BlockingState.PREF_PERMITTED_APPS, apps.toSet())
                                .commit(),
                        )
                    }
                    "saveBlockedApps" -> {
                        val apps = call.argument<List<String>>("packageNames") ?: emptyList()
                        try {
                            result.success(sessionRepository.updateBlockedApps(apps))
                        } catch (error: IllegalArgumentException) {
                            result.error(
                                "ACTIVE_APPS_LOCKED",
                                error.message,
                                null,
                            )
                        }
                    }
                    "startBlocking" -> {
                        val blockedApps = call.argument<List<String>>("blockedApps") ?: emptyList()
                        val endTimeMillis = call.argument<Long>("endTimeMillis") ?: 0L
                        val wholeDevice = call.argument<Boolean>("wholeDevice") ?: false
                        try {
                            require(endTimeMillis > System.currentTimeMillis()) {
                                "The blocking end time must be in the future"
                            }
                            require(wholeDevice || blockedApps.isNotEmpty()) {
                                "Select at least one app or choose whole-device mode"
                            }
                            startBlocking(blockedApps, endTimeMillis, wholeDevice)
                            result.success(true)
                        } catch (error: IllegalArgumentException) {
                            result.error("INVALID_BLOCKING_REQUEST", error.message, null)
                        } catch (error: SecurityException) {
                            clearFailedBlockingState()
                            result.error(
                                "SERVICE_PERMISSION",
                                "Foreground service permission was denied",
                                error.message,
                            )
                        } catch (error: IllegalStateException) {
                            clearFailedBlockingState()
                            result.error(
                                "SERVICE_START_FAILED",
                                "Foreground service could not be started",
                                error.message,
                            )
                        }
                    }
                    "requestDeviceLock" -> {
                        val locked = FocusBlockerAccessibilityService.lockScreenNow()
                        if (!locked) {
                            sharedPreferences.edit()
                                .putBoolean(BlockingState.PREF_DEVICE_LOCK_REQUESTED, true)
                                .apply()
                        }
                        result.success(locked)
                    }
                    "pauseBlocking" -> {
                        try {
                            pauseBlockingSession()
                            result.success(true)
                        } catch (error: IllegalArgumentException) {
                            result.error("PAUSE_NOT_AVAILABLE", error.message, null)
                        } catch (error: IllegalStateException) {
                            result.error("PAUSE_SAVE_FAILED", error.message, null)
                        }
                    }
                    "startSchedules" -> {
                        val blockedApps = call.argument<List<String>>("blockedApps") ?: emptyList()
                        val schedules =
                            call.argument<List<Map<String, Any>>>("schedules") ?: emptyList()
                        try {
                            require(blockedApps.isNotEmpty()) { "Select at least one app" }
                            require(schedules.isNotEmpty()) { "Add at least one schedule" }
                            val json = JSONArray()
                            val entries = mutableListOf<BlockingState.ScheduleEntry>()
                            schedules.forEach { schedule ->
                                val start =
                                    (schedule["startMinutes"] as? Number)?.toInt() ?: -1
                                val end = (schedule["endMinutes"] as? Number)?.toInt() ?: -1
                                val days = (schedule["days"] as? List<*>)
                                    ?.mapNotNull { (it as? Number)?.toInt() }
                                    ?: emptyList()
                                require(
                                    start in 0..1439 &&
                                        end in 0..1439 &&
                                        start != end &&
                                        days.isNotEmpty() &&
                                        days.all { it in 1..7 },
                                ) {
                                    "Schedule times and days are invalid"
                                }
                                entries.add(
                                    BlockingState.ScheduleEntry(start, end, days.toSet()),
                                )
                                json.put(
                                    JSONObject().apply {
                                        put("startMinutes", start)
                                        put("endMinutes", end)
                                        put("days", JSONArray(days))
                                    },
                                )
                            }
                            require(!BlockingState.schedulesOverlap(entries)) {
                                "Schedule windows cannot overlap, including across midnight"
                            }
                            startSchedules(blockedApps, json.toString())
                            result.success(true)
                        } catch (error: IllegalArgumentException) {
                            result.error("INVALID_SCHEDULE_REQUEST", error.message, null)
                        } catch (error: SecurityException) {
                            // Only roll back the schedules; a one-time session
                            // that is still running must keep blocking.
                            sessionRepository.stopSchedules()
                            result.error(
                                "SERVICE_PERMISSION",
                                "Foreground service permission was denied",
                                error.message,
                            )
                        } catch (error: IllegalStateException) {
                            sessionRepository.stopSchedules()
                            result.error(
                                "SERVICE_START_FAILED",
                                "Foreground service could not be started",
                                error.message,
                            )
                        }
                    }
                    "stopBlocking" -> {
                        stopBlocking()
                        result.success(true)
                    }
                    "stopSchedules" -> {
                        try {
                            val keepOneShot = sessionRepository.stopSchedules()
                            if (keepOneShot) {
                                reconcileBlocking()
                            } else {
                                stopService(Intent(this, AppBlockingService::class.java))
                            }
                            result.success(true)
                        } catch (error: IllegalStateException) {
                            result.error(
                                "SCHEDULE_REMOVE_FAILED",
                                "Could not remove the schedules",
                                error.message,
                            )
                        } catch (error: SecurityException) {
                            result.error(
                                "SERVICE_PERMISSION",
                                "Foreground service permission was denied",
                                error.message,
                            )
                        }
                    }
                    "reconcileBlocking" -> {
                        result.success(reconcileBlocking())
                    }
                    "isBlockingActive" -> result.success(isBlockingActive())
                    "getBlockingStatus" -> result.success(getBlockingStatus())
                    else -> result.notImplemented()
                }
            }
    }

    override fun onResume() {
        super.onResume()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            pendingNotificationPermissionResult?.let {
                pendingNotificationPermissionResult = null
                it.success(isNotificationEnabled())
            }
        }
        if (::sharedPreferences.isInitialized) reconcileBlocking()
    }

    private fun isNotificationEnabled(): Boolean {
        val runtimePermissionGranted =
            Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        return runtimePermissionGranted && NotificationManagerCompat
            .from(this)
            .areNotificationsEnabled()
    }

    private fun requestNotificationPermission(result: MethodChannel.Result) {
        if (isNotificationEnabled()) {
            result.success(true)
            return
        }
        pendingNotificationPermissionResult = result
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(
                arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                REQUEST_NOTIFICATIONS,
            )
        } else {
            openNotificationSettings()
        }
    }

    @Deprecated("Deprecated in Android; retained for the notification permission callback")
    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQUEST_NOTIFICATIONS) return
        val result = pendingNotificationPermissionResult ?: return
        pendingNotificationPermissionResult = null
        result.success(isNotificationEnabled())
    }

    private fun openNotificationSettings() {
        val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
            putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
            putExtra("app_package", packageName)
            putExtra("app_uid", applicationInfo.uid)
        }
        startActivity(intent)
    }

    private fun canScheduleExactAlarms(): Boolean {
        val alarmManager = getSystemService(ALARM_SERVICE) as AlarmManager
        return BlockingState.canScheduleExactAlarms(alarmManager)
    }

    private fun openExactAlarmSettings() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        val exactAlarmIntent = Intent(
            Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
            Uri.parse("package:$packageName"),
        )
        val intent = if (exactAlarmIntent.resolveActivity(packageManager) != null) {
            exactAlarmIntent
        } else {
            Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:$packageName"),
            )
        }
        startActivity(intent)
    }

    private fun isAccessibilityServiceEnabled(): Boolean {
        val manager = getSystemService(ACCESSIBILITY_SERVICE) as? AccessibilityManager
            ?: return false
        return manager.getEnabledAccessibilityServiceList(
            AccessibilityServiceInfo.FEEDBACK_ALL_MASK,
        ).any { info ->
            val serviceInfo = info.resolveInfo?.serviceInfo ?: return@any false
            serviceInfo.packageName == packageName &&
                serviceInfo.name == FocusBlockerAccessibilityService::class.java.name
        }
    }

    private fun startBlocking(
        blockedApps: List<String>,
        endTimeMillis: Long,
        wholeDevice: Boolean,
    ) {
        sessionRepository.startOneShot(blockedApps, endTimeMillis, wholeDevice)
        startBlockingService(
            Intent(this, AppBlockingService::class.java).apply {
                action = AppBlockingService.ACTION_START_BLOCKING
            },
        )
    }

    private fun startSchedules(blockedApps: List<String>, schedulesJson: String) {
        sessionRepository.startSchedules(blockedApps, schedulesJson)
        check(BoundaryReceiver.reconcile(this)) {
            "The schedule was saved but native blocking could not be started"
        }
    }

    private fun startBlockingService(intent: Intent) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(intent)
        } else {
            startService(intent)
        }
    }

    private fun stopBlocking() {
        sessionRepository.stop()
        stopService(Intent(this, AppBlockingService::class.java))
    }

    private fun pauseBlockingSession() {
        val now = System.currentTimeMillis()
        val pauseUntil = sessionRepository.pauseForFiveMinutes()
        stopService(Intent(this, AppBlockingService::class.java))
        val boundary = minOf(
            pauseUntil,
            BlockingState.nextBlockingBoundary(sharedPreferences, now),
        )
        BoundaryReceiver.scheduleReconciliation(
            this,
            (boundary - now).coerceAtLeast(1_000L),
        )
    }

    private fun clearFailedBlockingState() {
        sessionRepository.clearFailedStart()
    }

    private fun isBlockingActive(): Boolean =
        BlockingState.isSessionActive(sharedPreferences)

    private fun getBlockingStatus(): Map<String, Any> =
        sessionRepository.status() + mapOf(
            "exactAlarmsAllowed" to canScheduleExactAlarms(),
            "accessibilityConnected" to isAccessibilityServiceEnabled(),
            "notificationsEnabled" to isNotificationEnabled(),
            "supportsWholeDeviceLock" to (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P),
            "nativeServiceActive" to isBlockingServiceRunning(),
        )

    @Suppress("DEPRECATION")
    private fun isBlockingServiceRunning(): Boolean {
        val manager = getSystemService(ACTIVITY_SERVICE) as ActivityManager
        return manager.getRunningServices(Int.MAX_VALUE).any {
            it.service.className == AppBlockingService::class.java.name
        }
    }

    private fun reconcileBlocking(): Boolean {
        BlockingState.reanchorIfElapsedClockReset(sharedPreferences)
        return BoundaryReceiver.reconcile(this)
    }

    private companion object {
        const val REQUEST_NOTIFICATIONS = 1001
    }
}
