import 'package:material_ui/material_ui.dart';
import 'package:flutter/services.dart';
import '../services/native_service.dart';
import 'active_lock_screen.dart';
import 'app_selection_screen.dart';
import 'schedule_screen.dart';
import 'blocking_health_screen.dart';

enum _TimerType { oneTime, daily }

enum _BlockingScope { allApps, selectedApps }

class TimerScreen extends StatefulWidget {
  const TimerScreen({super.key});

  @override
  State<TimerScreen> createState() => _TimerScreenState();
}

class _TimerScreenState extends State<TimerScreen> with WidgetsBindingObserver {
  final _hoursController = TextEditingController();
  final _minutesController = TextEditingController();
  final _hoursFocusNode = FocusNode();
  final _minutesFocusNode = FocusNode();
  _TimerType _timerType = _TimerType.oneTime;
  _BlockingScope _scope = _BlockingScope.selectedApps;
  bool _showCustomDuration = false;
  int _selectedAppCount = 0;
  bool _isStarting = false;
  bool _hasActiveSession = false;
  bool _hasDailySchedule = false;
  bool _oneTimeActive = false;
  bool _isBlockingNow = false;
  bool _isNativeStatusKnown = false;
  int _nextBoundaryMillis = 0;
  String? _nativeStatusError;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    _refreshNativeState();
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.resumed) _refreshNativeState();
  }

  Future<void> _refreshNativeState() async {
    final status = await NativeService.getBlockingStatus();
    if (!mounted) return;
    setState(() {
      _isNativeStatusKnown = status != null;
      _nativeStatusError = status == null
          ? 'Native session status is unavailable. Retry before starting.'
          : null;
      if (status == null) return;
      _selectedAppCount = status.blockedApps.length;
      _hasDailySchedule = status.scheduleEnabled;
      _oneTimeActive = status.oneTimeActive;
      _hasActiveSession = status.sessionConfigured;
      _isBlockingNow = status.isActive;
      _nextBoundaryMillis = status.nextBoundaryMillis;
    });
  }

  Future<bool?> _isBlockingCurrentlyActive() async {
    final status = await NativeService.getBlockingStatus();
    return status?.sessionConfigured;
  }

  Future<void> _chooseApps() async {
    final changed = await Navigator.push<bool>(
      context,
      MaterialPageRoute(
        builder: (_) => const AppSelectionScreen(returnSelection: true),
      ),
    );
    if (changed == true) _refreshNativeState();
  }

  Future<void> _openCurrentSession() async {
    await Navigator.push(
      context,
      MaterialPageRoute(
        builder: (_) => _hasDailySchedule
            ? const ScheduleScreen()
            : const ActiveLockScreen(),
      ),
    );
    if (!mounted) return;
    await _refreshNativeState();
  }

  Future<void> _disconnect() async {
    if (_isStarting) return;
    if (_timerType == _TimerType.daily) {
      // Scheduling stays available while a one-time session is running. The
      // schedule screen rejects windows that would start before that session
      // ends.
      if (_scope == _BlockingScope.allApps) {
        _showMessage(
          'Daily whole-device blocking is not available yet. Choose selected apps.',
        );
        return;
      }
      if (_selectedAppCount == 0) {
        _showMessage('Select at least one app for the daily timer.');
        return;
      }
      if (!mounted) return;
      await Navigator.push(
        context,
        MaterialPageRoute(builder: (_) => const ScheduleScreen()),
      );
      if (mounted) await _refreshNativeState();
      return;
    }

    final hours = int.tryParse(_hoursController.text) ?? 0;
    final minutes = int.tryParse(_minutesController.text) ?? 0;
    if (hours < 0 || hours > 999 || minutes < 0 || minutes > 59) {
      _showMessage(
        'Hours must be between 0 and 999, and minutes between 0 and 59.',
      );
      return;
    }
    if (hours == 0 && minutes == 0) {
      _showMessage('Enter a duration greater than zero.');
      return;
    }
    if (_scope == _BlockingScope.allApps &&
        (hours > 12 || (hours == 12 && minutes > 0))) {
      _showMessage('Whole-device sessions are limited to 12 hours.');
      return;
    }
    final sessionConfigured = await _isBlockingCurrentlyActive();
    if (sessionConfigured == null) {
      _showMessage('Could not read the native session state. Try again.');
      return;
    }
    if (sessionConfigured) {
      if (mounted) {
        setState(() => _hasActiveSession = true);
        _showMessage(
          'Apps are already disconnected. End the current session before starting another timer.',
        );
      }
      return;
    }
    if (_scope == _BlockingScope.selectedApps && _selectedAppCount == 0) {
      _showMessage('Select at least one app to disconnect.');
      return;
    }

    if (!await NativeService.isAccessibilityServiceEnabled()) {
      _showMessage(
        'Enable Disconnect accessibility before starting; blocking will not '
        'work while Android has disabled the service.',
      );
      await NativeService.openAccessibilitySettings();
      return;
    }

    setState(() => _isStarting = true);
    final status = await NativeService.getBlockingStatus();
    if (status == null) {
      if (mounted) setState(() => _isStarting = false);
      _showMessage('Could not read selected apps from native storage.');
      return;
    }
    final blockedApps = status.blockedApps;
    if (_scope == _BlockingScope.allApps) {
      if (!status.supportsWholeDeviceLock) {
        if (mounted) setState(() => _isStarting = false);
        _showMessage(
          'Whole-device locking requires Android 9 (API 28) or newer.',
        );
        return;
      }
      final confirmed = await _confirmWholeDeviceSession(hours, minutes);
      if (confirmed != true || !mounted) {
        setState(() => _isStarting = false);
        return;
      }
    }
    final endTime = DateTime.now().add(
      Duration(hours: hours, minutes: minutes),
    );
    try {
      final started = await NativeService.startBlocking(
        blockedApps,
        endTime,
        wholeDevice: _scope == _BlockingScope.allApps,
      );
      if (!started) {
        throw const NativeServiceException(
          'START_FAILED',
          'The blocking session could not be started.',
        );
      }
      if (_scope == _BlockingScope.allApps) {
        await NativeService.requestDeviceLock();
      }
    } on NativeServiceException catch (error) {
      if (!mounted) return;
      setState(() => _isStarting = false);
      _showMessage(error.message);
      return;
    }
    if (!mounted) return;
    setState(() => _isStarting = false);
    Navigator.pushReplacement(
      context,
      MaterialPageRoute(builder: (_) => const ActiveLockScreen()),
    );
  }

  void _showMessage(String message) {
    ScaffoldMessenger.of(
      context,
    ).showSnackBar(SnackBar(content: Text(message)));
  }

  Future<bool?> _confirmWholeDeviceSession(int hours, int minutes) {
    final duration = Duration(hours: hours, minutes: minutes);
    return showDialog<bool>(
      context: context,
      builder: (dialogContext) => AlertDialog(
        title: const Text('Confirm whole-device lock'),
        content: Text(
          'Disconnect will lock the screen for up to '
          '${duration.inHours}h ${duration.inMinutes.remainder(60)}m. '
          'Emergency calling and system controls remain available, but '
          'device and OEM behavior can vary.',
        ),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(dialogContext, false),
            child: const Text('Cancel'),
          ),
          FilledButton(
            onPressed: () => Navigator.pop(dialogContext, true),
            child: const Text('Confirm lock'),
          ),
        ],
      ),
    );
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    _hoursController.dispose();
    _minutesController.dispose();
    _hoursFocusNode.dispose();
    _minutesFocusNode.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    return Scaffold(
      appBar: AppBar(
        title: const Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Text('Disconnect', style: TextStyle(fontWeight: FontWeight.bold)),
            Text(
              'Choose when and what to disconnect',
              style: TextStyle(fontSize: 12, color: Colors.grey),
            ),
          ],
        ),
        backgroundColor: Colors.transparent,
        actions: [
          IconButton(
            tooltip: 'Always-allowed apps',
            icon: const Icon(Icons.shield_outlined),
            onPressed: () async {
              await Navigator.push<bool>(
                context,
                MaterialPageRoute(
                  builder: (_) => const AppSelectionScreen(
                    returnSelection: true,
                    permittedSelection: true,
                  ),
                ),
              );
              if (mounted) _refreshNativeState();
            },
          ),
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
          padding: const EdgeInsets.fromLTRB(20, 8, 20, 24),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.stretch,
            children: [
              _buildWelcomeCard(theme),
              const SizedBox(height: 20),
              if (_nativeStatusError != null) ...[
                Card(
                  child: ListTile(
                    leading: const Icon(
                      Icons.sync_problem,
                      color: Colors.orange,
                    ),
                    title: Text(_nativeStatusError!),
                    trailing: IconButton(
                      tooltip: 'Retry native status',
                      onPressed: _refreshNativeState,
                      icon: const Icon(Icons.refresh),
                    ),
                  ),
                ),
                const SizedBox(height: 16),
              ],
              if (_hasDailySchedule) ...[
                _buildScheduleStatus(theme),
                const SizedBox(height: 16),
              ],
              if (_hasActiveSession) ...[
                OutlinedButton.icon(
                  onPressed: _openCurrentSession,
                  icon: const Icon(Icons.timer_outlined),
                  label: Text(
                    _hasDailySchedule
                        ? 'Manage schedules'
                        : 'View remaining time',
                  ),
                  style: OutlinedButton.styleFrom(
                    minimumSize: const Size.fromHeight(52),
                    shape: RoundedRectangleBorder(
                      borderRadius: BorderRadius.circular(16),
                    ),
                  ),
                ),
                const SizedBox(height: 12),
                _buildActiveSessionNotice(theme),
                const SizedBox(height: 16),
              ],
              _buildTimerTypeSelector(theme),
              const SizedBox(height: 20),
              if (_timerType == _TimerType.oneTime)
                _buildDuration(theme)
              else
                _buildDailyIntro(theme),
              const SizedBox(height: 20),
              _buildScopeSelector(theme),
              const SizedBox(height: 20),
              ElevatedButton.icon(
                onPressed:
                    _isStarting ||
                        !_isNativeStatusKnown ||
                        (_timerType == _TimerType.oneTime && _hasActiveSession)
                    ? null
                    : _disconnect,
                icon: Icon(
                  _timerType == _TimerType.daily
                      ? Icons.schedule
                      : Icons.power_settings_new,
                ),
                label: Text(
                  _isStarting
                      ? 'Starting...'
                      : _timerType == _TimerType.daily
                      ? 'Set daily timer'
                      : 'Disconnect',
                ),
                style: ElevatedButton.styleFrom(
                  padding: const EdgeInsets.symmetric(vertical: 18),
                  backgroundColor: theme.colorScheme.primary,
                  foregroundColor: Colors.black,
                  shape: RoundedRectangleBorder(
                    borderRadius: BorderRadius.circular(18),
                  ),
                ),
              ),
              const SizedBox(height: 28),
            ],
          ),
        ),
      ),
    );
  }

  Widget _buildActiveSessionNotice(ThemeData theme) {
    return Container(
      padding: const EdgeInsets.all(14),
      decoration: BoxDecoration(
        color: theme.colorScheme.surface,
        borderRadius: BorderRadius.circular(16),
        border: Border.all(color: Colors.white10),
      ),
      child: Row(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          const Icon(Icons.info_outline, color: Color(0xFF03DAC6)),
          const SizedBox(width: 10),
          Expanded(
            child: Text(
              _hasDailySchedule && _oneTimeActive
                  ? 'A one-time session and schedules are active. You can add '
                        'or edit schedules, but they must start after the '
                        'one-time session ends. Another one-time session is '
                        'blocked until this one or the schedules end.'
                  : _hasDailySchedule
                  ? 'Schedules are set. You can add or edit them, but another '
                        'one-time session can only start after you end the '
                        'schedules.'
                  : 'A one-time session is running. You can add a schedule, '
                        'but it must start after this session ends, and another '
                        'one-time session can only start after this one ends.',
              style: const TextStyle(color: Colors.white70, height: 1.35),
            ),
          ),
        ],
      ),
    );
  }

  Widget _buildScheduleStatus(ThemeData theme) {
    final boundary = DateTime.fromMillisecondsSinceEpoch(_nextBoundaryMillis);
    final localizations = MaterialLocalizations.of(context);
    final boundaryLabel =
        '${localizations.formatMediumDate(boundary)} at '
        '${localizations.formatTimeOfDay(TimeOfDay.fromDateTime(boundary))}';
    return Container(
      padding: const EdgeInsets.all(18),
      decoration: BoxDecoration(
        color: theme.colorScheme.secondary.withValues(alpha: 0.12),
        borderRadius: BorderRadius.circular(20),
        border: Border.all(
          color: theme.colorScheme.secondary.withValues(alpha: 0.3),
        ),
      ),
      child: Row(
        children: [
          const Icon(Icons.event_repeat, color: Color(0xFF03DAC6), size: 28),
          const SizedBox(width: 14),
          Expanded(
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Text(
                  _isBlockingNow
                      ? 'Schedule is blocking now'
                      : 'Schedule enabled',
                  style: const TextStyle(fontWeight: FontWeight.bold),
                ),
                const SizedBox(height: 4),
                Text(
                  _isBlockingNow
                      ? 'Current window ends $boundaryLabel'
                      : 'Next block starts $boundaryLabel',
                  style: const TextStyle(color: Colors.white70),
                ),
              ],
            ),
          ),
        ],
      ),
    );
  }

  Widget _buildWelcomeCard(ThemeData theme) {
    return Container(
      padding: const EdgeInsets.all(20),
      decoration: BoxDecoration(
        gradient: LinearGradient(
          colors: [
            theme.colorScheme.primary.withValues(alpha: 0.22),
            theme.colorScheme.secondary.withValues(alpha: 0.08),
          ],
          begin: Alignment.topLeft,
          end: Alignment.bottomRight,
        ),
        borderRadius: BorderRadius.circular(26),
        border: Border.all(
          color: theme.colorScheme.primary.withValues(alpha: 0.24),
        ),
      ),
      child: Row(
        children: [
          CircleAvatar(
            radius: 28,
            backgroundColor: theme.colorScheme.primary.withValues(alpha: 0.18),
            child: Icon(
              Icons.self_improvement_rounded,
              color: theme.colorScheme.primary,
              size: 30,
            ),
          ),
          const SizedBox(width: 16),
          const Expanded(
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Text(
                  'Make room for focus',
                  style: TextStyle(fontSize: 20, fontWeight: FontWeight.bold),
                ),
                SizedBox(height: 5),
                Text(
                  'Set a timer, then choose the apps you want to pause.',
                  style: TextStyle(color: Colors.white70, height: 1.35),
                ),
              ],
            ),
          ),
        ],
      ),
    );
  }

  Widget _buildTimerTypeSelector(ThemeData theme) {
    return SegmentedButton<_TimerType>(
      segments: const [
        ButtonSegment(
          value: _TimerType.oneTime,
          icon: Icon(Icons.timer_outlined),
          label: Text('One-time'),
        ),
        ButtonSegment(
          value: _TimerType.daily,
          icon: Icon(Icons.event_repeat),
          label: Text('Schedule'),
        ),
      ],
      selected: {_timerType},
      onSelectionChanged: (value) => setState(() => _timerType = value.first),
      style: ButtonStyle(
        shape: WidgetStatePropertyAll(
          RoundedRectangleBorder(borderRadius: BorderRadius.circular(16)),
        ),
      ),
    );
  }

  Widget _buildDuration(ThemeData theme) {
    final presets = <String, Duration>{
      '25m': const Duration(minutes: 25),
      '45m': const Duration(minutes: 45),
      '1h': const Duration(hours: 1),
      '2h': const Duration(hours: 2),
    };
    final currentMinutes =
        (int.tryParse(_hoursController.text) ?? 0) * 60 +
        (int.tryParse(_minutesController.text) ?? 0);

    return Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        const Text(
          'Set your focus duration',
          style: TextStyle(fontSize: 18, fontWeight: FontWeight.bold),
        ),
        const SizedBox(height: 6),
        const Text(
          'Choose a quick duration or enter a custom time.',
          style: TextStyle(color: Colors.grey),
        ),
        const SizedBox(height: 18),
        Wrap(
          spacing: 8,
          runSpacing: 8,
          children: [
            for (final entry in presets.entries)
              ChoiceChip(
                label: Text(entry.key),
                selected:
                    !_showCustomDuration &&
                    currentMinutes == entry.value.inMinutes,
                onSelected: _hasActiveSession
                    ? null
                    : (_) {
                        setState(() {
                          _showCustomDuration = false;
                          _hoursController.text = entry.value.inHours
                              .toString();
                          _minutesController.text = (entry.value.inMinutes % 60)
                              .toString();
                        });
                      },
              ),
            ChoiceChip(
              label: const Text('Custom'),
              selected: _showCustomDuration,
              onSelected: _hasActiveSession
                  ? null
                  : (_) => setState(() => _showCustomDuration = true),
            ),
          ],
        ),
        if (_showCustomDuration) ...[
          const SizedBox(height: 16),
          Row(
            mainAxisAlignment: MainAxisAlignment.center,
            children: [
              _buildNumberField(_hoursController, _hoursFocusNode, 'Hours'),
              Padding(
                padding: const EdgeInsets.symmetric(horizontal: 14),
                child: Text(
                  ':',
                  style: TextStyle(
                    fontSize: 42,
                    color: theme.colorScheme.primary,
                  ),
                ),
              ),
              _buildNumberField(
                _minutesController,
                _minutesFocusNode,
                'Minutes',
              ),
            ],
          ),
        ],
      ],
    );
  }

  Widget _buildNumberField(
    TextEditingController controller,
    FocusNode focusNode,
    String label,
  ) {
    return SizedBox(
      width: 112,
      child: Column(
        children: [
          TextField(
            controller: controller,
            focusNode: focusNode,
            enabled: !_hasActiveSession,
            keyboardType: TextInputType.number,
            textAlign: TextAlign.center,
            inputFormatters: [
              FilteringTextInputFormatter.digitsOnly,
              LengthLimitingTextInputFormatter(label == 'Minutes' ? 2 : 3),
            ],
            style: const TextStyle(fontSize: 38, fontWeight: FontWeight.w300),
            decoration: const InputDecoration(
              hintText: '00',
              hintStyle: TextStyle(
                color: Color(0xFFB0BEC5),
                fontSize: 38,
                fontWeight: FontWeight.w300,
              ),
              contentPadding: EdgeInsets.symmetric(vertical: 14),
            ),
            onEditingComplete: () {
              final val = controller.text;
              if (val.isNotEmpty && label == 'Minutes' && val.length < 2) {
                controller.text = val.padLeft(2, '0');
              }
              focusNode.unfocus();
            },
          ),
          const SizedBox(height: 8),
          Text(
            label,
            style: const TextStyle(
              color: Colors.white70,
              fontSize: 13,
              fontWeight: FontWeight.w500,
            ),
          ),
        ],
      ),
    );
  }

  Widget _buildDailyIntro(ThemeData theme) {
    return Container(
      padding: const EdgeInsets.all(18),
      decoration: BoxDecoration(
        color: theme.colorScheme.secondary.withValues(alpha: 0.12),
        borderRadius: BorderRadius.circular(20),
        border: Border.all(
          color: theme.colorScheme.secondary.withValues(alpha: 0.3),
        ),
      ),
      child: const Row(
        children: [
          Icon(Icons.wb_sunny_outlined, color: Color(0xFF03DAC6), size: 30),
          SizedBox(width: 14),
          Expanded(
            child: Text(
              'Set a repeating From and To window. Selected apps will disconnect automatically every day.',
              style: TextStyle(color: Colors.white70),
            ),
          ),
        ],
      ),
    );
  }

  Widget _buildScopeSelector(ThemeData theme) {
    return Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        const Text(
          'What should be disconnected?',
          style: TextStyle(fontSize: 18, fontWeight: FontWeight.bold),
        ),
        const SizedBox(height: 12),
        _scopeTile(
          theme,
          _BlockingScope.allApps,
          Icons.phone_android,
          'Select all apps',
          'Lock the whole device during this timer.',
        ),
        const SizedBox(height: 10),
        _scopeTile(
          theme,
          _BlockingScope.selectedApps,
          Icons.apps,
          'Selected apps',
          _selectedAppCount == 0
              ? 'Choose installed apps to disconnect.'
              : '$_selectedAppCount app${_selectedAppCount == 1 ? '' : 's'} selected.',
        ),
        if (_scope == _BlockingScope.selectedApps && _selectedAppCount > 0)
          Align(
            alignment: Alignment.centerRight,
            child: TextButton.icon(
              onPressed: _chooseApps,
              icon: const Icon(Icons.edit_outlined),
              label: const Text('Edit selected apps'),
            ),
          ),
      ],
    );
  }

  Widget _scopeTile(
    ThemeData theme,
    _BlockingScope scope,
    IconData icon,
    String title,
    String subtitle,
  ) {
    final selected = _scope == scope;
    return InkWell(
      onTap: () {
        setState(() => _scope = scope);
        if (scope == _BlockingScope.selectedApps && _selectedAppCount == 0) {
          _chooseApps();
        }
      },
      borderRadius: BorderRadius.circular(18),
      child: AnimatedContainer(
        duration: const Duration(milliseconds: 220),
        padding: const EdgeInsets.all(16),
        decoration: BoxDecoration(
          color: selected
              ? theme.colorScheme.primary.withValues(alpha: 0.14)
              : theme.colorScheme.surface,
          borderRadius: BorderRadius.circular(18),
          border: Border.all(
            color: selected ? theme.colorScheme.primary : Colors.white10,
          ),
        ),
        child: Row(
          children: [
            Icon(
              icon,
              color: selected ? theme.colorScheme.primary : Colors.grey,
            ),
            const SizedBox(width: 14),
            Expanded(
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  Text(
                    title,
                    style: const TextStyle(fontWeight: FontWeight.bold),
                  ),
                  const SizedBox(height: 3),
                  Text(
                    subtitle,
                    style: const TextStyle(color: Colors.grey, fontSize: 12),
                  ),
                ],
              ),
            ),
            Icon(
              selected ? Icons.radio_button_checked : Icons.radio_button_off,
              color: selected ? theme.colorScheme.primary : Colors.grey,
            ),
          ],
        ),
      ),
    );
  }
}
