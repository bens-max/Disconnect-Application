import 'dart:async';
import 'package:material_ui/material_ui.dart';
import '../services/native_service.dart';
import '../utils/schedule.dart';

class ScheduleScreen extends StatefulWidget {
  const ScheduleScreen({super.key});

  @override
  State<ScheduleScreen> createState() => _ScheduleScreenState();
}

class _ScheduleScreenState extends State<ScheduleScreen>
    with WidgetsBindingObserver {
  TimeOfDay _from = const TimeOfDay(hour: 9, minute: 0);
  TimeOfDay _to = const TimeOfDay(hour: 17, minute: 0);
  bool _isSaving = false;
  bool _isPausing = false;
  List<ScheduledWindow> _schedules = [];
  int? _editingIndex;
  Set<int> _days = {1, 2, 3, 4, 5, 6, 7};
  String? _loadError;
  bool _isBlockingNow = false;
  bool _isPaused = false;
  int _pauseUsesRemaining = 4;
  int _pauseUntilMillis = 0;
  bool _oneTimeActive = false;
  int _oneTimeEndMillis = 0;
  int _nextBoundaryMillis = 0;
  Timer? _statusRefreshTimer;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    _loadSchedules();
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.resumed) _loadSchedules();
  }

  @override
  void dispose() {
    _statusRefreshTimer?.cancel();
    WidgetsBinding.instance.removeObserver(this);
    super.dispose();
  }

  /// Reloads the pause/blocking state when the next boundary is reached, so a
  /// five-minute pause visibly ends without leaving the screen.
  void _scheduleStatusRefresh() {
    _statusRefreshTimer?.cancel();
    if (_nextBoundaryMillis <= 0) return;
    final delay = DateTime.fromMillisecondsSinceEpoch(
      _nextBoundaryMillis,
    ).difference(DateTime.now());
    if (delay <= Duration.zero) return;
    _statusRefreshTimer = Timer(
      delay + const Duration(seconds: 1),
      _loadSchedules,
    );
  }

  Future<void> _loadSchedules() async {
    final status = await NativeService.getBlockingStatus();
    if (!mounted) return;
    if (status == null) {
      setState(
        () => _loadError = 'Could not load schedules from native storage.',
      );
      return;
    }
    setState(() {
      _schedules = status.schedules;
      _isBlockingNow = status.isActive;
      _isPaused = status.isPaused;
      _pauseUsesRemaining = status.pauseUsesRemaining;
      _pauseUntilMillis = status.pauseUntilMillis;
      _oneTimeActive = status.oneTimeActive;
      _oneTimeEndMillis = status.oneTimeEndTimeMillis;
      _nextBoundaryMillis = status.nextBoundaryMillis;
      _loadError = null;
    });
    _scheduleStatusRefresh();
  }

  Future<void> _pauseForFiveMinutes() async {
    if (_isPausing) return;
    setState(() => _isPausing = true);
    try {
      final paused = await NativeService.pauseBlocking();
      if (!paused) {
        if (mounted) setState(() => _isPausing = false);
        _showMessage('Could not pause blocking. Try again.');
        return;
      }
      await _loadSchedules();
      if (!mounted) return;
      setState(() => _isPausing = false);
      _showMessage(
        'Paused for 5 minutes — $_pauseUsesRemaining breaks left today.',
      );
    } on NativeServiceException catch (error) {
      if (!mounted) return;
      setState(() => _isPausing = false);
      _showMessage(error.message);
    }
  }

  void _showMessage(String message) {
    ScaffoldMessenger.of(
      context,
    ).showSnackBar(SnackBar(content: Text(message)));
  }

  int _minutes(TimeOfDay time) => time.hour * 60 + time.minute;

  Future<void> _pickTime(bool isFrom) async {
    final selected = await showTimePicker(
      context: context,
      initialTime: isFrom ? _from : _to,
      helpText: isFrom ? 'Daily schedule starts at' : 'Daily schedule ends at',
    );
    if (selected == null || !mounted) return;
    setState(() {
      if (isFrom) {
        _from = selected;
      } else {
        _to = selected;
      }
    });
  }

  Future<void> _startSchedule() async {
    if (_isSaving) return;
    final window = ScheduleWindow(
      startMinutes: _minutes(_from),
      endMinutes: _minutes(_to),
    );
    if (!window.isValid) {
      ScaffoldMessenger.of(context).showSnackBar(
        const SnackBar(content: Text('From and To times must be different')),
      );
      return;
    }
    if (_days.isEmpty) {
      ScaffoldMessenger.of(
        context,
      ).showSnackBar(const SnackBar(content: Text('Select at least one day')));
      return;
    }

    final status = await NativeService.getBlockingStatus();
    if (!mounted) return;
    if (status == null) {
      ScaffoldMessenger.of(context).showSnackBar(
        const SnackBar(
          content: Text('Could not read the native session state.'),
        ),
      );
      return;
    }
    final blockedApps = status.blockedApps;
    if (blockedApps.isEmpty) {
      ScaffoldMessenger.of(context).showSnackBar(
        const SnackBar(content: Text('Select at least one app first')),
      );
      return;
    }
    final editedIndex = _editingIndex;
    final replacement = ScheduledWindow(
      startMinutes: _minutes(_from),
      endMinutes: _minutes(_to),
      days: Set<int>.from(_days),
    );
    if (status.oneTimeActive && status.oneTimeEndTimeMillis > 0) {
      final oneTimeEnd = DateTime.fromMillisecondsSinceEpoch(
        status.oneTimeEndTimeMillis,
      );
      final now = DateTime.now();
      if (oneTimeEnd.isAfter(now) &&
          replacement.conflictsWithRange(now, oneTimeEnd)) {
        _showMessage(
          'This schedule would start before the running one-time session ends '
          '${_formatBoundary(status.oneTimeEndTimeMillis)}. Choose a schedule '
          'that starts after it ends.',
        );
        return;
      }
    }
    for (var index = 0; index < _schedules.length; index++) {
      if (index != editedIndex && replacement.overlaps(_schedules[index])) {
        final conflicting = _schedules[index];
        ScaffoldMessenger.of(context).showSnackBar(
          SnackBar(
            content: Text(
              'This window overlaps ${_formatScheduleTime(conflicting.startMinutes)}–'
              '${_formatScheduleTime(conflicting.endMinutes)} on '
              '${_daysDescription(conflicting)}. Overnight windows also '
              'overlap the following day.',
            ),
          ),
        );
        await _loadSchedules();
        return;
      }
    }

    final schedules = List<ScheduledWindow>.from(_schedules);
    if (editedIndex == null) {
      schedules.add(replacement);
    } else {
      schedules[editedIndex] = replacement;
    }
    setState(() => _isSaving = true);
    try {
      final saved = await NativeService.startSchedules(
        blockedApps,
        schedules.map((schedule) => schedule.toJson()).toList(),
      );
      if (!saved) {
        throw const NativeServiceException(
          'SCHEDULE_SAVE_FAILED',
          'Could not save the schedule.',
        );
      }
      if (!mounted) return;
      setState(() {
        _schedules = schedules;
        _editingIndex = null;
        _days = {1, 2, 3, 4, 5, 6, 7};
        _isSaving = false;
      });
      ScaffoldMessenger.of(context).showSnackBar(
        SnackBar(
          content: Text(
            editedIndex == null ? 'Schedule added' : 'Schedule updated',
          ),
        ),
      );
      await _loadSchedules();
    } on NativeServiceException catch (error) {
      if (!mounted) return;
      setState(() => _isSaving = false);
      ScaffoldMessenger.of(
        context,
      ).showSnackBar(SnackBar(content: Text(error.message)));
    }
  }

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    return Scaffold(
      appBar: AppBar(
        title: const Text('Schedules'),
        backgroundColor: Colors.transparent,
      ),
      body: SingleChildScrollView(
        padding: const EdgeInsets.all(24),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.stretch,
          children: [
            if (_loadError != null)
              Card(
                child: ListTile(
                  title: Text(_loadError!),
                  trailing: IconButton(
                    tooltip: 'Retry',
                    onPressed: _loadSchedules,
                    icon: const Icon(Icons.refresh),
                  ),
                ),
              ),
            if (_oneTimeActive) ...[
              Card(
                child: ListTile(
                  leading: const Icon(
                    Icons.timer_outlined,
                    color: Color(0xFF03DAC6),
                  ),
                  title: const Text('One-time session in progress'),
                  subtitle: Text(
                    _oneTimeEndMillis > 0
                        ? 'Schedules must start after '
                              '${_formatBoundary(_oneTimeEndMillis)}. Your '
                              'current session keeps blocking until then.'
                        : 'Schedules must start after the current one-time '
                              'session ends.',
                  ),
                ),
              ),
              const SizedBox(height: 12),
            ],
            if (_schedules.isNotEmpty && _nextBoundaryMillis > 0) ...[
              Card(
                child: ListTile(
                  leading: Icon(
                    _isBlockingNow ? Icons.block : Icons.event_available,
                  ),
                  title: Text(_isBlockingNow ? 'Blocking now' : 'Next block'),
                  subtitle: Text(
                    _isBlockingNow
                        ? 'Current window ends ${_formatBoundary(_nextBoundaryMillis)}'
                        : 'Starts ${_formatBoundary(_nextBoundaryMillis)}',
                  ),
                ),
              ),
              const SizedBox(height: 12),
            ],
            if (_schedules.isNotEmpty || _oneTimeActive) ...[
              _buildBreaksCard(theme),
              const SizedBox(height: 16),
            ],
            if (_schedules.isNotEmpty) ...[
              const Text(
                'Your schedules',
                style: TextStyle(fontSize: 18, fontWeight: FontWeight.bold),
              ),
              const SizedBox(height: 10),
              ..._schedules.map(_buildSavedSchedule),
              const SizedBox(height: 24),
            ],
            Text(
              _editingIndex == null ? 'Add schedule' : 'Edit schedule',
              style: TextStyle(fontSize: 18, fontWeight: FontWeight.bold),
            ),
            const SizedBox(height: 14),
            _buildTimeTile('FROM', _from, true),
            const SizedBox(height: 16),
            _buildTimeTile('TO', _to, false),
            const SizedBox(height: 18),
            const Text('Days', style: TextStyle(fontWeight: FontWeight.bold)),
            const SizedBox(height: 10),
            Wrap(
              spacing: 8,
              runSpacing: 8,
              children: List.generate(7, (index) {
                final day = index + 1;
                final selected = _days.contains(day);
                const names = ['Mon', 'Tue', 'Wed', 'Thu', 'Fri', 'Sat', 'Sun'];
                return FilterChip(
                  label: Text(names[index]),
                  selected: selected,
                  onSelected: (value) => setState(() {
                    if (value) {
                      _days.add(day);
                    } else {
                      _days.remove(day);
                    }
                  }),
                );
              }),
            ),
            const SizedBox(height: 24),
            ElevatedButton.icon(
              onPressed: _isSaving ? null : _startSchedule,
              icon: _isSaving
                  ? const SizedBox(
                      width: 18,
                      height: 18,
                      child: CircularProgressIndicator(strokeWidth: 2),
                    )
                  : const Icon(Icons.schedule),
              label: Text(
                _editingIndex == null ? 'Add schedule' : 'Save schedule',
              ),
              style: ElevatedButton.styleFrom(
                padding: const EdgeInsets.symmetric(vertical: 18),
                backgroundColor: theme.colorScheme.primary,
                foregroundColor: Colors.black,
              ),
            ),
            if (_editingIndex != null) ...[
              const SizedBox(height: 8),
              TextButton(
                onPressed: _isSaving
                    ? null
                    : () => setState(() {
                        _editingIndex = null;
                        _days = {1, 2, 3, 4, 5, 6, 7};
                      }),
                child: const Text('Cancel edit'),
              ),
            ],
          ],
        ),
      ),
    );
  }

  Widget _buildBreaksCard(ThemeData theme) {
    final pausedUntil = _pauseUntilMillis > 0
        ? DateTime.fromMillisecondsSinceEpoch(_pauseUntilMillis)
        : null;
    final canPause = _isBlockingNow && !_isPaused && _pauseUsesRemaining > 0;
    final subtitle = _isPaused
        ? (pausedUntil != null
              ? 'Blocking resumes automatically at '
                    '${_formatBoundary(_pauseUntilMillis)}. '
                    '$_pauseUsesRemaining of 4 breaks left today.'
              : 'Blocking resumes automatically. '
                    '$_pauseUsesRemaining of 4 breaks left today.')
        : _isBlockingNow
        ? '$_pauseUsesRemaining of 4 five-minute breaks left today.'
        : 'Available while a blocking session is active. '
              '$_pauseUsesRemaining of 4 five-minute breaks left today.';
    return Container(
      padding: const EdgeInsets.all(16),
      decoration: BoxDecoration(
        color: theme.colorScheme.secondary.withValues(alpha: 0.12),
        borderRadius: BorderRadius.circular(20),
        border: Border.all(
          color: theme.colorScheme.secondary.withValues(alpha: 0.3),
        ),
      ),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Row(
            children: [
              const Icon(
                Icons.pause_circle_outline,
                color: Color(0xFF03DAC6),
                size: 28,
              ),
              const SizedBox(width: 12),
              Expanded(
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Text(
                      _isPaused ? 'Paused for 5 minutes' : 'Five-minute breaks',
                      style: const TextStyle(fontWeight: FontWeight.bold),
                    ),
                    const SizedBox(height: 4),
                    Text(
                      subtitle,
                      style: const TextStyle(color: Colors.white70),
                    ),
                  ],
                ),
              ),
            ],
          ),
          if (_isBlockingNow && !_isPaused) ...[
            const SizedBox(height: 12),
            SizedBox(
              width: double.infinity,
              child: OutlinedButton.icon(
                onPressed: _isPausing || !canPause
                    ? null
                    : _pauseForFiveMinutes,
                icon: _isPausing
                    ? const SizedBox(
                        width: 18,
                        height: 18,
                        child: CircularProgressIndicator(strokeWidth: 2),
                      )
                    : const Icon(Icons.pause_circle_outline),
                label: Text(
                  _pauseUsesRemaining > 0
                      ? 'Pause blocking for 5 minutes'
                      : 'No five-minute breaks left today',
                ),
              ),
            ),
          ],
        ],
      ),
    );
  }

  Widget _buildSavedSchedule(ScheduledWindow schedule) {
    final theme = Theme.of(context);
    const names = ['Mon', 'Tue', 'Wed', 'Thu', 'Fri', 'Sat', 'Sun'];
    final dayNames = schedule.days
        .where((day) => day >= 1 && day <= 7)
        .map((day) => names[day - 1])
        .join(', ');
    return Container(
      margin: const EdgeInsets.only(bottom: 10),
      padding: const EdgeInsets.symmetric(horizontal: 16, vertical: 12),
      decoration: BoxDecoration(
        color: theme.colorScheme.surface,
        borderRadius: BorderRadius.circular(16),
      ),
      child: Row(
        children: [
          Expanded(
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Text(
                  '${_formatScheduleTime(schedule.startMinutes)} - ${_formatScheduleTime(schedule.endMinutes)}',
                  style: const TextStyle(
                    fontSize: 16,
                    fontWeight: FontWeight.bold,
                  ),
                ),
                const SizedBox(height: 4),
                Text(dayNames, style: const TextStyle(color: Colors.grey)),
              ],
            ),
          ),
          IconButton(
            tooltip: 'Edit schedule',
            onPressed: _isSaving ? null : () => _editSchedule(schedule),
            icon: const Icon(Icons.edit_outlined),
          ),
          IconButton(
            tooltip: 'Delete schedule',
            onPressed: _isSaving ? null : () => _deleteSchedule(schedule),
            icon: const Icon(Icons.delete_outline),
          ),
        ],
      ),
    );
  }

  String _formatScheduleTime(int minutes) {
    final time = TimeOfDay(hour: minutes ~/ 60, minute: minutes % 60);
    return time.format(context);
  }

  String _formatBoundary(int millis) {
    final boundary = DateTime.fromMillisecondsSinceEpoch(millis);
    final localizations = MaterialLocalizations.of(context);
    return '${localizations.formatMediumDate(boundary)} at '
        '${localizations.formatTimeOfDay(TimeOfDay.fromDateTime(boundary))}';
  }

  Future<void> _deleteSchedule(ScheduledWindow schedule) async {
    final status = await NativeService.getBlockingStatus();
    if (!mounted) return;
    if (status == null) {
      ScaffoldMessenger.of(context).showSnackBar(
        const SnackBar(
          content: Text('Could not read the native session state.'),
        ),
      );
      return;
    }
    final schedules = List<ScheduledWindow>.from(_schedules);
    final index = schedules.indexOf(schedule);
    if (index < 0) return;
    schedules.removeAt(index);
    setState(() => _isSaving = true);
    try {
      if (schedules.isEmpty) {
        if (!await NativeService.stopSchedules()) {
          throw const NativeServiceException(
            'SCHEDULE_REMOVE_FAILED',
            'Could not remove the last schedule.',
          );
        }
      } else if (!await NativeService.startSchedules(
        status.blockedApps,
        schedules.map((item) => item.toJson()).toList(),
      )) {
        throw const NativeServiceException(
          'SCHEDULE_SAVE_FAILED',
          'Could not update the schedules.',
        );
      }
      if (!mounted) return;
      setState(() {
        _schedules = schedules;
        _isSaving = false;
        if (_editingIndex == index) _editingIndex = null;
        if (_editingIndex != null && _editingIndex! > index) {
          _editingIndex = _editingIndex! - 1;
        }
      });
      await _loadSchedules();
    } on NativeServiceException catch (error) {
      if (!mounted) return;
      setState(() => _isSaving = false);
      ScaffoldMessenger.of(
        context,
      ).showSnackBar(SnackBar(content: Text(error.message)));
    }
  }

  void _editSchedule(ScheduledWindow schedule) {
    setState(() {
      _editingIndex = _schedules.indexOf(schedule);
      _from = TimeOfDay(
        hour: schedule.startMinutes ~/ 60,
        minute: schedule.startMinutes % 60,
      );
      _to = TimeOfDay(
        hour: schedule.endMinutes ~/ 60,
        minute: schedule.endMinutes % 60,
      );
      _days = Set<int>.from(schedule.days);
    });
  }

  String _daysDescription(ScheduledWindow schedule) {
    const names = ['Mon', 'Tue', 'Wed', 'Thu', 'Fri', 'Sat', 'Sun'];
    return schedule.days.map((day) => names[day - 1]).join(', ');
  }

  Widget _buildTimeTile(String label, TimeOfDay time, bool isFrom) {
    final theme = Theme.of(context);
    return InkWell(
      onTap: () => _pickTime(isFrom),
      borderRadius: BorderRadius.circular(20),
      child: AnimatedContainer(
        duration: const Duration(milliseconds: 220),
        padding: const EdgeInsets.all(20),
        decoration: BoxDecoration(
          color: theme.colorScheme.surface,
          borderRadius: BorderRadius.circular(20),
          border: Border.all(
            color: theme.colorScheme.primary.withValues(alpha: 0.18),
          ),
        ),
        child: Row(
          mainAxisAlignment: MainAxisAlignment.spaceBetween,
          children: [
            Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Text(
                  label,
                  style: TextStyle(
                    color: theme.colorScheme.secondary,
                    letterSpacing: 2,
                    fontSize: 11,
                    fontWeight: FontWeight.bold,
                  ),
                ),
                const SizedBox(height: 4),
                Text(
                  time.format(context),
                  style: const TextStyle(
                    fontSize: 30,
                    fontWeight: FontWeight.w300,
                  ),
                ),
              ],
            ),
            Icon(Icons.edit_outlined, color: theme.colorScheme.primary),
          ],
        ),
      ),
    );
  }
}
