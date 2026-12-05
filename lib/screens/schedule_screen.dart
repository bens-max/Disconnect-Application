import 'package:material_ui/material_ui.dart';
import '../services/native_service.dart';
import '../utils/schedule.dart';

class ScheduleScreen extends StatefulWidget {
  const ScheduleScreen({super.key});

  @override
  State<ScheduleScreen> createState() => _ScheduleScreenState();
}

class _ScheduleScreenState extends State<ScheduleScreen> {
  TimeOfDay _from = const TimeOfDay(hour: 9, minute: 0);
  TimeOfDay _to = const TimeOfDay(hour: 17, minute: 0);
  bool _isSaving = false;
  List<ScheduledWindow> _schedules = [];
  int? _editingIndex;
  Set<int> _days = {1, 2, 3, 4, 5, 6, 7};
  String? _loadError;
  bool _isBlockingNow = false;
  int _nextBoundaryMillis = 0;

  @override
  void initState() {
    super.initState();
    _loadSchedules();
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
      _nextBoundaryMillis = status.nextBoundaryMillis;
      _loadError = null;
    });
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
        const SnackBar(content: Text('Could not read the native session state.')),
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
        if (!await NativeService.stopBlocking()) {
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
