import 'package:flutter/foundation.dart';
import 'package:flutter/services.dart';
import '../utils/schedule.dart';

/// Service for communicating with native Android code via MethodChannel
class NativeService {
  static const platform = MethodChannel('com.disconnect/native');
  static const _callTimeout = Duration(seconds: 8);

  static Future<T?> _invoke<T>(
    String method, [
    Map<String, dynamic>? arguments,
  ]) => platform.invokeMethod<T>(method, arguments).timeout(_callTimeout);

  static Future<T?> _invokeWithTimeout<T>(String method, Duration timeout) =>
      platform.invokeMethod<T>(method).timeout(timeout);

  static NativeServiceException _exception(Object error) {
    if (error is PlatformException) {
      return NativeServiceException(
        error.code,
        error.message ?? error.toString(),
      );
    }
    return NativeServiceException('NATIVE_SERVICE_ERROR', error.toString());
  }

  /// Initialize the native service
  static Future<void> initialize() async {
    try {
      await _invoke<bool>('initialize');
    } catch (e) {
      debugPrint('Error initializing native service: $e');
    }
  }

  static Future<bool> isAccessibilityServiceEnabled() async {
    try {
      final result = await _invoke<bool>('isAccessibilityServiceEnabled');
      return result ?? false;
    } catch (e) {
      debugPrint('Error checking accessibility service: $e');
      return false;
    }
  }

  static Future<bool> isExactAlarmPermissionEnabled() async {
    try {
      return await _invoke<bool>('isExactAlarmPermissionEnabled') ?? true;
    } on PlatformException catch (error) {
      throw _exception(error);
    }
  }

  static Future<bool> openExactAlarmSettings() async {
    try {
      return await _invoke<bool>('openExactAlarmSettings') ?? false;
    } on PlatformException catch (error) {
      throw _exception(error);
    }
  }

  /// Start app blocking with native Android services
  ///
  /// [blockedApps] - List of package names to block
  /// [endTime] - DateTime when blocking should end
  static Future<bool> startBlocking(
    List<String> blockedApps,
    DateTime endTime, {
    bool wholeDevice = false,
  }) async {
    try {
      final result = await _invoke<bool>('startBlocking', {
        'blockedApps': blockedApps,
        'endTimeMillis': endTime.millisecondsSinceEpoch,
        'wholeDevice': wholeDevice,
      });
      return result ?? false;
    } on Object catch (error) {
      final exception = _exception(error);
      debugPrint('Error starting native blocking: ${exception.message}');
      throw exception;
    }
  }

  static Future<bool> requestDeviceLock() async {
    try {
      final result = await _invoke<bool>('requestDeviceLock');
      return result ?? false;
    } catch (e) {
      debugPrint('Error requesting device lock: $e');
      return false;
    }
  }

  static Future<bool> pauseBlocking() async {
    try {
      final result = await _invoke<bool>('pauseBlocking');
      return result ?? false;
    } on Object catch (error) {
      throw _exception(error);
    }
  }

  /// Opens the system Accessibility settings page. The actual permission is
  /// granted by the user there; checking it is done through
  /// [isAccessibilityServiceEnabled].
  static Future<bool> openAccessibilitySettings() async {
    try {
      final result = await _invoke<bool>('openAccessibilitySettings');
      return result ?? false;
    } catch (e) {
      debugPrint('Error opening accessibility settings: $e');
      return false;
    }
  }

  static Future<bool> isNotificationEnabled() async {
    try {
      final result = await _invoke<bool>('isNotificationPermissionEnabled');
      return result ?? true;
    } catch (e) {
      debugPrint('Error checking notification permission: $e');
      return true;
    }
  }

  static Future<bool> requestNotificationPermission() async {
    try {
      final result = await _invokeWithTimeout<bool>(
        'requestNotificationPermission',
        const Duration(minutes: 5),
      );
      return result ?? false;
    } catch (e) {
      debugPrint('Error requesting notification permission: $e');
      return false;
    }
  }

  static Future<bool> openNotificationSettings() async {
    try {
      final result = await _invoke<bool>('openNotificationSettings');
      return result ?? false;
    } catch (e) {
      debugPrint('Error opening notification settings: $e');
      return false;
    }
  }

  static Future<bool> isBatteryOptimizationIgnored() async {
    try {
      final result = await _invoke<bool>('isBatteryOptimizationIgnored');
      return result ?? false;
    } catch (e) {
      debugPrint('Error checking battery optimization: $e');
      return false;
    }
  }

  static Future<bool> openBatteryOptimizationSettings() async {
    try {
      final result = await _invoke<bool>('openBatteryOptimizationSettings');
      return result ?? false;
    } catch (e) {
      debugPrint('Error opening battery optimization settings: $e');
      return false;
    }
  }

  static Future<List<String>?> getPermittedApps() async {
    try {
      final result = await _invoke<List<dynamic>>('getPermittedApps');
      if (result == null) return null;
      return List<String>.from(result);
    } catch (e) {
      debugPrint('Error getting permitted apps: $e');
      return null;
    }
  }

  static Future<bool> saveBlockedApps(List<String> packageNames) async {
    try {
      final result = await _invoke<bool>('saveBlockedApps', {
        'packageNames': packageNames,
      });
      return result ?? false;
    } catch (e) {
      debugPrint('Error saving blocked apps: $e');
      return false;
    }
  }

  static Future<bool> savePermittedApps(List<String> packageNames) async {
    try {
      final result = await _invoke<bool>('savePermittedApps', {
        'packageNames': packageNames,
      });
      return result ?? false;
    } catch (e) {
      debugPrint('Error saving permitted apps: $e');
      return false;
    }
  }

  static Future<bool> startSchedules(
    List<String> blockedApps,
    List<Map<String, dynamic>> schedules,
  ) async {
    try {
      final result = await _invoke<bool>('startSchedules', {
        'blockedApps': blockedApps,
        'schedules': schedules,
      });
      return result ?? false;
    } on Object catch (error) {
      throw _exception(error);
    }
  }

  /// Remove every scheduled window. A running one-time session is preserved.
  static Future<bool> stopSchedules() async {
    try {
      final result = await _invoke<bool>('stopSchedules');
      return result ?? false;
    } on Object catch (error) {
      throw _exception(error);
    }
  }

  /// Stop app blocking
  static Future<bool> stopBlocking() async {
    try {
      final result = await _invoke<bool>('stopBlocking');
      return result ?? false;
    } catch (e) {
      debugPrint('Error stopping native blocking: $e');
      return false;
    }
  }

  static Future<bool> reconcileBlocking() async {
    try {
      return await _invoke<bool>('reconcileBlocking') ?? false;
    } on Object catch (error) {
      throw _exception(error);
    }
  }

  /// Check if native blocking is currently active
  static Future<bool> isBlockingActive() async {
    try {
      final result = await _invoke<bool>('isBlockingActive');
      return result ?? false;
    } catch (e) {
      debugPrint('Error checking blocking status: $e');
      return false;
    }
  }

  /// Get current blocking status
  static Future<BlockingStatus?> getBlockingStatus() async {
    try {
      final result = await _invoke<Map<dynamic, dynamic>>('getBlockingStatus');

      if (result == null) {
        return null;
      }

      return BlockingStatus(
        isActive: result['isActive'] as bool? ?? false,
        timeLeftMillis: result['timeLeftMillis'] as int? ?? 0,
        endTimeMillis: result['endTimeMillis'] as int? ?? 0,
        blockedApps: List<String>.from(
          (result['blockedApps'] as List<dynamic>?) ?? [],
        ),
        wholeDevice: result['wholeDevice'] as bool? ?? false,
        scheduleEnabled: result['scheduleEnabled'] as bool? ?? false,
        isPaused: result['isPaused'] as bool? ?? false,
        pauseUsesRemaining: result['pauseUsesRemaining'] as int? ?? 4,
        pauseUntilMillis: result['pauseUntilMillis'] as int? ?? 0,
        oneTimeActive: result['oneTimeActive'] as bool? ?? false,
        oneTimeEndTimeMillis:
            result['oneTimeEndTimeMillis'] as int? ??
            result['endTimeMillis'] as int? ??
            0,
        nextBoundaryMillis:
            result['nextBoundaryMillis'] as int? ??
            result['endTimeMillis'] as int? ??
            0,
        accessibilityConnected:
            result['accessibilityConnected'] as bool? ?? false,
        notificationsEnabled: result['notificationsEnabled'] as bool? ?? false,
        supportsWholeDeviceLock:
            result['supportsWholeDeviceLock'] as bool? ?? false,
        schedules: ((result['schedules'] as List<dynamic>?) ?? const [])
            .map(
              (schedule) => ScheduledWindow.fromJson(
                Map<String, dynamic>.from(schedule as Map),
              ),
            )
            .toList(),
        permittedApps: List<String>.from(
          (result['permittedApps'] as List<dynamic>?) ?? [],
        ),
        nativeServiceActive: result['nativeServiceActive'] as bool? ?? false,
        lastTransitionMillis: result['lastTransitionMillis'] as int? ?? 0,
        exactAlarmsAllowed: result['exactAlarmsAllowed'] as bool? ?? true,
      );
    } catch (e) {
      debugPrint('Error getting blocking status: $e');
      return null;
    }
  }
}

/// Model class for blocking status information
class BlockingStatus {
  final bool isActive;
  final int timeLeftMillis;
  final int endTimeMillis;
  final List<String> blockedApps;
  final bool wholeDevice;
  final bool scheduleEnabled;
  final bool isPaused;
  final int pauseUsesRemaining;
  final int pauseUntilMillis;
  final bool oneTimeActive;
  final int oneTimeEndTimeMillis;
  final int nextBoundaryMillis;
  final bool accessibilityConnected;
  final bool notificationsEnabled;
  final bool supportsWholeDeviceLock;
  final List<ScheduledWindow> schedules;
  final List<String> permittedApps;
  final bool nativeServiceActive;
  final int lastTransitionMillis;
  final bool exactAlarmsAllowed;

  BlockingStatus({
    required this.isActive,
    required this.timeLeftMillis,
    required this.endTimeMillis,
    required this.blockedApps,
    required this.wholeDevice,
    required this.scheduleEnabled,
    required this.isPaused,
    required this.pauseUsesRemaining,
    required this.pauseUntilMillis,
    required this.oneTimeActive,
    required this.oneTimeEndTimeMillis,
    required this.nextBoundaryMillis,
    required this.accessibilityConnected,
    required this.notificationsEnabled,
    required this.supportsWholeDeviceLock,
    required this.schedules,
    required this.permittedApps,
    required this.nativeServiceActive,
    required this.lastTransitionMillis,
    required this.exactAlarmsAllowed,
  });

  factory BlockingStatus.empty() => BlockingStatus(
    isActive: false,
    timeLeftMillis: 0,
    endTimeMillis: 0,
    blockedApps: [],
    wholeDevice: false,
    scheduleEnabled: false,
    isPaused: false,
    pauseUsesRemaining: 4,
    pauseUntilMillis: 0,
    oneTimeActive: false,
    oneTimeEndTimeMillis: 0,
    nextBoundaryMillis: 0,
    accessibilityConnected: false,
    notificationsEnabled: false,
    supportsWholeDeviceLock: false,
    schedules: [],
    permittedApps: [],
    nativeServiceActive: false,
    lastTransitionMillis: 0,
    exactAlarmsAllowed: true,
  );

  Duration get timeLeft => Duration(milliseconds: timeLeftMillis);

  DateTime get endTime => DateTime.fromMillisecondsSinceEpoch(endTimeMillis);

  bool get sessionConfigured =>
      isActive || scheduleEnabled || isPaused || oneTimeActive;

  @override
  String toString() =>
      'BlockingStatus(isActive: $isActive, timeLeft: $timeLeft, '
      'blockedApps: ${blockedApps.length})';
}

class NativeServiceException implements Exception {
  final String code;
  final String message;

  const NativeServiceException(this.code, this.message);

  @override
  String toString() => message;
}
