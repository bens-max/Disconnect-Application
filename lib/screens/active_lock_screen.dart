import 'dart:async';
import 'package:material_ui/material_ui.dart';
import '../services/native_service.dart';
import '../utils/schedule.dart';
import 'timer_screen.dart';
import 'blocking_health_screen.dart';

class ActiveLockScreen extends StatefulWidget {
  const ActiveLockScreen({super.key});

  @override
  State<ActiveLockScreen> createState() => _ActiveLockScreenState();
}

class _ActiveLockScreenState extends State<ActiveLockScreen>
    with WidgetsBindingObserver {
  final ValueNotifier<Duration> _timeLeft = ValueNotifier(Duration.zero);

  Timer? _timer;
  List<ScheduledWindow> _schedules = [];
  bool _accessibilityEnabled = false;
  String _statusMessage = 'Initializing...';
  bool _permissionDialogVisible = false;
  BuildContext? _permissionDialogContext;
  bool _nativeBlockingStarted = false;
  bool _showEmergencyExit = false;
  bool _isPaused = false;
  bool _isBlockingActive = false;
  bool _sessionConfigured = false;
  int _pauseUsesRemaining = 4;
  int _blockedAppCount = 0;
  bool _wholeDeviceBlocking = false;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    _bootstrap();
  }

  Future<void> _bootstrap() async {
    final status = await NativeService.getBlockingStatus();
    if (status == null) {
      _setStatus(
        'Could not read the native session state. Retry from the app.',
      );
      return;
    }
    _updateNativeConfiguration(status);
    await _checkPermissions();
    await _startCountdown();
  }

  void _updateNativeConfiguration(BlockingStatus status) {
    final changed =
        _blockedAppCount != status.blockedApps.length ||
        _wholeDeviceBlocking != status.wholeDevice ||
        _schedules.length != status.schedules.length ||
        _isPaused != status.isPaused ||
        _isBlockingActive != status.isActive ||
        _sessionConfigured != status.sessionConfigured ||
        _pauseUsesRemaining != status.pauseUsesRemaining;
    void update() {
      _blockedAppCount = status.blockedApps.length;
      _wholeDeviceBlocking = status.wholeDevice;
      _schedules = status.schedules;
      _isPaused = status.isPaused;
      _isBlockingActive = status.isActive;
      _sessionConfigured = status.sessionConfigured;
      _pauseUsesRemaining = status.pauseUsesRemaining;
    }

    if (mounted && changed) {
      setState(update);
    } else {
      update();
    }
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.resumed) {
      _refreshFromNative();
    }
  }

  Future<void> _refreshFromNative() async {
    await _checkPermissions();
    if (_nativeBlockingStarted) {
      await _syncWithNative();
    }
  }

  Future<void> _checkPermissions() async {
    final isEnabled = await NativeService.isAccessibilityServiceEnabled();
    if (!mounted) return;

    setState(() {
      _accessibilityEnabled = isEnabled;
      _statusMessage = isEnabled
          ? 'Accessibility service enabled'
          : 'Accessibility service is off — apps are NOT being blocked';
      _showEmergencyExit = !isEnabled;
    });

    if (isEnabled) {
      _dismissPermissionDialog();
      if (!_nativeBlockingStarted) {
        _nativeBlockingStarted = true;
        try {
          await _startNativeBlocking();
          await _refreshEmergencyExitAvailability();
        } on NativeServiceException catch (error) {
          _nativeBlockingStarted = false;
          _showEmergencyExit = true;
          _setStatus(error.message);
        }
      }
      return;
    }

    _showPermissionDialog();
  }

  void _showPermissionDialog() {
    if (_permissionDialogVisible || !mounted) return;
    _permissionDialogVisible = true;
    showDialog(
      context: context,
      barrierDismissible: false,
      builder: (dialogContext) {
        _permissionDialogContext = dialogContext;
        return AlertDialog(
          title: const Text('Allow Disconnect to detect app launches?'),
          content: const Text(
            'Android requires an accessibility service so Disconnect can see '
            'which app you open. Disconnect only reads the package name of the '
            'foreground app. It never reads screen text, passwords or messages, '
            'and nothing leaves this device.\n\n'
            'Enable Disconnect under Settings → Accessibility to make blocking '
            'work.',
          ),
          actions: [
            TextButton(
              onPressed: () async {
                Navigator.pop(dialogContext);
                await NativeService.openAccessibilitySettings();
              },
              child: const Text('Open settings'),
            ),
            TextButton(
              onPressed: () async {
                Navigator.pop(dialogContext);
                await _endSession();
              },
              child: const Text('End session'),
            ),
          ],
        );
      },
    ).then((_) {
      _permissionDialogVisible = false;
      _permissionDialogContext = null;
    });
  }

  void _dismissPermissionDialog() {
    if (!_permissionDialogVisible) return;
    final dialogContext = _permissionDialogContext;
    if (dialogContext != null && dialogContext.mounted) {
      Navigator.of(dialogContext).pop();
    }
    _permissionDialogVisible = false;
    _permissionDialogContext = null;
  }

  Future<bool> _startNativeBlocking() async {
    final status = await NativeService.getBlockingStatus();
    if (!mounted || status == null) {
      _setStatus('Could not read the native session state.');
      return false;
    }
    _updateNativeConfiguration(status);
    final configured = status.sessionConfigured;
    _nativeBlockingStarted = configured;
    _setStatus(
      status.isPaused
          ? 'Paused — blocking resumes automatically'
          : status.scheduleEnabled
          ? status.isActive
                ? 'Daily schedule is blocking selected apps'
                : 'Waiting for the next scheduled window'
          : status.isActive
          ? status.wholeDevice
                ? 'Whole-device lock is active'
                : 'Blocking active for ${status.blockedApps.length} app(s)'
          : 'No active blocking session',
    );
    return configured;
  }

  void _setStatus(String message) {
    if (!mounted) return;
    final failure =
        message.toLowerCase().contains('failed') ||
        message.toLowerCase().contains('could not') ||
        message.toLowerCase().contains('no active');
    if (message == _statusMessage && failure == _showEmergencyExit) return;
    setState(() {
      _statusMessage = message;
      if (failure) {
        _showEmergencyExit = true;
      } else if (_accessibilityEnabled) {
        _showEmergencyExit = false;
      }
    });
  }

  Future<void> _refreshEmergencyExitAvailability() async {
    final nativeStatus = await NativeService.getBlockingStatus();
    if (!mounted || nativeStatus == null) {
      _setStatus('Could not refresh the native session state.');
      return;
    }
    _updateNativeConfiguration(nativeStatus);
    setState(() {
      _showEmergencyExit =
          !_accessibilityEnabled || !nativeStatus.sessionConfigured;
    });
  }

  Future<void> _startCountdown() async {
    final status = await NativeService.getBlockingStatus();
    if (!mounted || status == null) {
      _setStatus('Could not refresh the native session state.');
      return;
    }
    _updateNativeConfiguration(status);
    if (status.scheduleEnabled) {
      _startScheduleTicker(status.nextBoundaryMillis);
      return;
    }
    if (status.isPaused) {
      _startPauseTicker(status.timeLeft);
      return;
    }
    if (status.isActive) {
      _startTicker(DateTime.now().add(status.timeLeft));
    }
  }

  void _startPauseTicker(Duration untilReconcile) {
    _timer?.cancel();
    if (untilReconcile <= Duration.zero) {
      unawaited(_resumeAfterPause());
      return;
    }
    final target = DateTime.now().add(untilReconcile);

    void update() {
      final remaining = target.difference(DateTime.now());
      if (remaining <= Duration.zero) {
        _timer?.cancel();
        _timer = null;
        _timeLeft.value = Duration.zero;
        unawaited(_resumeAfterPause());
        return;
      }
      _timeLeft.value = remaining;
    }

    update();
    if (_timeLeft.value > Duration.zero) {
      _timer = Timer.periodic(const Duration(seconds: 1), (_) => update());
    }
  }

  void _startScheduleTicker(int boundaryMillis) {
    _timer?.cancel();
    final target = DateTime.fromMillisecondsSinceEpoch(boundaryMillis);

    void update() {
      final remaining = target.difference(DateTime.now());
      if (remaining <= Duration.zero) {
        _timer?.cancel();
        _timer = null;
        _timeLeft.value = Duration.zero;
        unawaited(_syncWithNative());
        return;
      }
      _timeLeft.value = remaining;
    }

    update();
    if (_timeLeft.value > Duration.zero) {
      _timer = Timer.periodic(const Duration(seconds: 1), (_) => update());
    }
  }

  Future<void> _resumeAfterPause() async {
    try {
      await NativeService.reconcileBlocking();
      await _syncWithNative();
    } on NativeServiceException catch (error) {
      _setStatus(error.message);
    }
  }

  void _startTicker(DateTime target) {
    _timer?.cancel();

    void update() {
      final remaining = target.difference(DateTime.now());
      if (remaining <= Duration.zero) {
        _timer?.cancel();
        _timer = null;
        _timeLeft.value = Duration.zero;
        _endSession();
        return;
      }
      _timeLeft.value = remaining;
    }

    update();
    _timer = Timer.periodic(const Duration(seconds: 1), (_) => update());
  }

  Future<void> _syncWithNative() async {
    final wasPaused = _isPaused;
    var status = await NativeService.getBlockingStatus();
    if (!mounted || status == null) {
      _setStatus('Could not refresh the native session state.');
      return;
    }
    _updateNativeConfiguration(status);
    if (status.isPaused && !status.scheduleEnabled) {
      _setStatus('Paused — blocking resumes automatically');
      _startPauseTicker(status.timeLeft);
      return;
    }
    if (status.scheduleEnabled) {
      _nativeBlockingStarted = true;
      _startScheduleTicker(status.nextBoundaryMillis);
      if (status.isActive && !status.nativeServiceActive) {
        _setStatus('Active window detected; reconnecting native blocking…');
        await NativeService.reconcileBlocking();
        status = await NativeService.getBlockingStatus() ?? status;
        if (!mounted) return;
        _updateNativeConfiguration(status);
        if (status.isActive && !status.nativeServiceActive) {
          _setStatus('The native blocking service is not running.');
          return;
        }
      }
      _startScheduleTicker(status.nextBoundaryMillis);
      _setStatus(
        status.isPaused
            ? 'Paused — blocking resumes automatically'
            : wasPaused && status.isActive
            ? 'Blocking resumed — ${status.pauseUsesRemaining} breaks left today'
            : status.isActive
            ? 'Apps are disconnected'
            : 'Next scheduled disconnect',
      );
      return;
    }
    if (status.isActive) {
      _nativeBlockingStarted = true;
      if (!status.nativeServiceActive) {
        _setStatus('Session active; reconnecting native blocking…');
        await NativeService.reconcileBlocking();
        status = await NativeService.getBlockingStatus() ?? status;
        if (!mounted) return;
        _updateNativeConfiguration(status);
        if (!status.nativeServiceActive) {
          _setStatus('The native blocking service is not running.');
          return;
        }
      }
      _startTicker(DateTime.now().add(status.timeLeft));
      if (wasPaused) {
        _setStatus(
          'Blocking resumed — ${status.pauseUsesRemaining} breaks left today',
        );
      }
      return;
    }

    // The native session ended while the app was in the background (expiry,
    // force-stop, service failure). Do not keep claiming it is active.
    _nativeBlockingStarted = false;
    _timer?.cancel();
    _timer = null;
    if (!mounted) return;
    Navigator.of(context).pushAndRemoveUntil(
      MaterialPageRoute(builder: (_) => const TimerScreen()),
      (_) => false,
    );
  }

  Future<void> _pauseForFiveMinutes() async {
    try {
      final paused = await NativeService.pauseBlocking();
      if (!paused) {
        _setStatus('Could not pause blocking. Try again.');
        return;
      }
      final status = await NativeService.getBlockingStatus();
      if (!mounted || status == null) {
        _setStatus('Could not refresh the paused session state.');
        return;
      }
      _updateNativeConfiguration(status);
      _setStatus(
        'Paused for 5 minutes — '
        '${status.pauseUsesRemaining} breaks left today.',
      );
      if (status.scheduleEnabled) {
        _startScheduleTicker(status.nextBoundaryMillis);
      } else {
        _startPauseTicker(status.timeLeft);
      }
    } on NativeServiceException catch (error) {
      _setStatus(error.message);
    }
  }

  Future<void> _endSession() async {
    _timer?.cancel();
    _timer = null;
    final stopped = await NativeService.stopBlocking();
    if (!stopped) {
      _setStatus(
        'Could not end the session in native storage. Retry when connected.',
      );
      return;
    }

    if (!mounted) return;
    _returnToTimerScreen();
  }

  void _returnToTimerScreen() {
    _timer?.cancel();
    _timer = null;
    _nativeBlockingStarted = false;
    Navigator.of(context).pushAndRemoveUntil(
      MaterialPageRoute(builder: (_) => const TimerScreen()),
      (_) => false,
    );
  }

  Future<void> _confirmEndSchedule() async {
    final shouldEnd = await showDialog<bool>(
      context: context,
      builder: (dialogContext) => AlertDialog(
        title: const Text('End schedule(s)?'),
        content: const Text(
          'Scheduled windows will stop blocking selected apps. A one-time '
          'session that is still running will keep blocking until it ends. '
          'You can start a new schedule from the home screen.',
        ),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(dialogContext, false),
            child: const Text('Keep blocking'),
          ),
          TextButton(
            onPressed: () => Navigator.pop(dialogContext, true),
            child: const Text('End schedule(s)'),
          ),
        ],
      ),
    );
    if (shouldEnd == true) await _endSchedules();
  }

  Future<void> _endSchedules() async {
    try {
      final stopped = await NativeService.stopSchedules();
      if (!stopped) {
        _setStatus('Could not end the schedules in native storage.');
        return;
      }
      await _syncWithNative();
    } on NativeServiceException catch (error) {
      _setStatus(error.message);
    }
  }

  Future<void> _confirmEmergencyExit() async {
    final shouldExit = await showDialog<bool>(
      context: context,
      barrierDismissible: false,
      builder: (dialogContext) => AlertDialog(
        title: const Text('Emergency exit?'),
        content: const Text(
          'This immediately ends blocking and clears the active native session. '
          'Use this only when the app or timer is stuck.',
        ),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(dialogContext, false),
            child: const Text('Keep blocking'),
          ),
          FilledButton(
            onPressed: () => Navigator.pop(dialogContext, true),
            child: const Text('End blocking now'),
          ),
        ],
      ),
    );
    if (shouldExit == true) await _endSession();
  }

  String _formatDuration(Duration duration) {
    String twoDigits(int n) => n.toString().padLeft(2, '0');
    final twoDigitMinutes = twoDigits(duration.inMinutes.remainder(60));
    final twoDigitSeconds = twoDigits(duration.inSeconds.remainder(60));
    return "${twoDigits(duration.inHours)}:$twoDigitMinutes:$twoDigitSeconds";
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    _timer?.cancel();
    _timeLeft.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    return Scaffold(
      appBar: AppBar(
        leading: IconButton(
          tooltip: 'Back to timers',
          icon: const Icon(Icons.arrow_back),
          onPressed: _returnToTimerScreen,
        ),
        title: const Text('Disconnected'),
        actions: [
          IconButton(
            tooltip: 'Blocking health',
            icon: const Icon(Icons.health_and_safety_outlined),
            onPressed: () => Navigator.push(
              context,
              MaterialPageRoute(builder: (_) => const BlockingHealthScreen()),
            ),
          ),
        ],
      ),
      body: SafeArea(
        child: SingleChildScrollView(
          padding: const EdgeInsets.all(24.0),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Center(
                child: Column(
                  children: [
                    Text(
                      _isPaused ? 'Pause ends in' : 'Time remaining',
                      style: const TextStyle(
                        fontSize: 16,
                        color: Color(0xFFB0BEC5),
                      ),
                    ),
                    const SizedBox(height: 16),
                    TweenAnimationBuilder<double>(
                      tween: Tween(begin: 0.96, end: 1),
                      duration: const Duration(milliseconds: 700),
                      curve: Curves.easeOutBack,
                      builder: (context, scale, child) =>
                          Transform.scale(scale: scale, child: child),
                      child: ValueListenableBuilder<Duration>(
                        valueListenable: _timeLeft,
                        builder: (context, timeLeft, _) => Text(
                          _formatDuration(timeLeft),
                          style: const TextStyle(
                            fontSize: 56,
                            fontWeight: FontWeight.bold,
                            color: Color(0xFF03DAC6),
                            fontFamily: 'monospace',
                          ),
                        ),
                      ),
                    ),
                  ],
                ),
              ),
              const SizedBox(height: 36),
              Container(
                width: double.infinity,
                padding: const EdgeInsets.all(14),
                decoration: BoxDecoration(
                  color: const Color(0xFF232323),
                  borderRadius: BorderRadius.circular(16),
                ),
                child: Row(
                  children: [
                    const Icon(Icons.info_outline, color: Color(0xFF03DAC6)),
                    const SizedBox(width: 10),
                    Expanded(child: Text(_statusMessage)),
                  ],
                ),
              ),
              const SizedBox(height: 16),
              Container(
                padding: const EdgeInsets.all(16),
                decoration: BoxDecoration(
                  color: const Color(0xFF232323),
                  borderRadius: BorderRadius.circular(20),
                  border: Border.all(color: Colors.white10),
                ),
                child: Row(
                  children: [
                    const Icon(
                      Icons.shield_rounded,
                      color: Color(0xFF03DAC6),
                      size: 32,
                    ),
                    const SizedBox(width: 12),
                    Expanded(
                      child: Column(
                        crossAxisAlignment: CrossAxisAlignment.start,
                        children: [
                          const Text(
                            'Blocking mode',
                            style: TextStyle(color: Colors.grey),
                          ),
                          const SizedBox(height: 3),
                          Text(
                            _wholeDeviceBlocking
                                ? 'Whole device'
                                : 'Selected apps',
                            style: const TextStyle(
                              fontSize: 16,
                              fontWeight: FontWeight.bold,
                            ),
                          ),
                        ],
                      ),
                    ),
                    Text(
                      _wholeDeviceBlocking
                          ? 'All apps'
                          : '$_blockedAppCount app${_blockedAppCount == 1 ? '' : 's'}',
                      style: const TextStyle(
                        color: Color(0xFF03DAC6),
                        fontWeight: FontWeight.bold,
                      ),
                    ),
                  ],
                ),
              ),
              if (_isBlockingActive && !_isPaused) ...[
                const SizedBox(height: 16),
                SizedBox(
                  width: double.infinity,
                  child: OutlinedButton.icon(
                    onPressed: _pauseUsesRemaining > 0
                        ? _pauseForFiveMinutes
                        : null,
                    icon: const Icon(Icons.pause_circle_outline),
                    label: Text(
                      _pauseUsesRemaining > 0
                          ? 'Pause blocking for 5 minutes'
                          : 'No five-minute breaks left today',
                    ),
                  ),
                ),
              ],
              if (_sessionConfigured) ...[
                const SizedBox(height: 8),
                Center(
                  child: Text(
                    '$_pauseUsesRemaining of 4 five-minute breaks left today',
                    style: const TextStyle(color: Colors.grey),
                    textAlign: TextAlign.center,
                  ),
                ),
              ],
              if (_schedules.isNotEmpty) ...[
                const SizedBox(height: 20),
                Center(
                  child: TextButton(
                    onPressed: _confirmEndSchedule,
                    child: const Text('End schedule(s)'),
                  ),
                ),
              ],
              if (_showEmergencyExit) ...[
                const SizedBox(height: 32),
                SizedBox(
                  width: double.infinity,
                  child: OutlinedButton.icon(
                    onPressed: _confirmEmergencyExit,
                    icon: const Icon(Icons.exit_to_app),
                    label: const Text('Emergency exit'),
                  ),
                ),
              ],
            ],
          ),
        ),
      ),
    );
  }
}
