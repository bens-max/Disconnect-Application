// Pure schedule math shared by the Dart UI and its unit tests.
import 'dart:convert';

class ScheduledWindow {
  final int startMinutes;
  final int endMinutes;
  final Set<int> days;

  const ScheduledWindow({
    required this.startMinutes,
    required this.endMinutes,
    required this.days,
  });

  bool get isValid =>
      startMinutes >= 0 &&
      startMinutes < 1440 &&
      endMinutes >= 0 &&
      endMinutes < 1440 &&
      startMinutes != endMinutes &&
      days.isNotEmpty &&
      days.every((day) => day >= 1 && day <= 7);

  bool overlaps(ScheduledWindow other) {
    if (!isValid || !other.isValid) return false;
    const weekMinutes = 7 * 1440;
    for (final first in _weeklyIntervals(this)) {
      for (final second in _weeklyIntervals(other)) {
        for (final weekOffset in [-weekMinutes, 0, weekMinutes]) {
          final shiftedStart = second.$1 + weekOffset;
          final shiftedEnd = second.$2 + weekOffset;
          if (first.$1 < shiftedEnd && shiftedStart < first.$2) {
            return true;
          }
        }
      }
    }
    return false;
  }

  bool isActiveAt(DateTime time) {
    if (!isValid) return false;
    final minutes = time.hour * 60 + time.minute;
    if (startMinutes < endMinutes) {
      return days.contains(time.weekday) &&
          minutes >= startMinutes &&
          minutes < endMinutes;
    }

    if (minutes >= startMinutes) return days.contains(time.weekday);
    final previousWeekday = time.weekday == DateTime.monday
        ? DateTime.sunday
        : time.weekday - 1;
    return minutes < endMinutes && days.contains(previousWeekday);
  }

  /// Whether this daily window is active at [start] or begins before [end].
  ///
  /// Used to keep a newly added schedule from overlapping the remaining part
  /// of a running one-time session.
  bool conflictsWithRange(DateTime start, DateTime end) {
    if (!isValid || !start.isBefore(end)) return false;
    if (isActiveAt(start)) return true;
    return nextBoundary(start).isBefore(end);
  }

  DateTime nextBoundary(DateTime now) {
    if (!isValid) {
      throw ArgumentError.value(this, 'schedule', 'Invalid schedule window');
    }

    if (isActiveAt(now)) {
      final minutes = now.hour * 60 + now.minute;
      final endDayOffset = startMinutes > endMinutes && minutes >= startMinutes
          ? 1
          : 0;
      return DateTime(
        now.year,
        now.month,
        now.day + endDayOffset,
        endMinutes ~/ 60,
        endMinutes % 60,
      );
    }

    for (var dayOffset = 0; dayOffset <= 7; dayOffset++) {
      final candidateDate = DateTime(
        now.year,
        now.month,
        now.day + dayOffset,
        startMinutes ~/ 60,
        startMinutes % 60,
      );
      if (days.contains(candidateDate.weekday) && candidateDate.isAfter(now)) {
        return candidateDate;
      }
    }
    throw StateError('No future schedule boundary found');
  }

  static Iterable<(int, int)> _weeklyIntervals(ScheduledWindow schedule) sync* {
    for (final day in schedule.days) {
      final start = (day - 1) * 1440 + schedule.startMinutes;
      final end = (day - 1) * 1440 + schedule.endMinutes;
      yield (start, end > start ? end : end + 1440);
    }
  }

  Map<String, dynamic> toJson() => {
    'startMinutes': startMinutes,
    'endMinutes': endMinutes,
    'days': days.toList()..sort(),
  };

  factory ScheduledWindow.fromJson(Map<String, dynamic> json) {
    return ScheduledWindow(
      startMinutes: json['startMinutes'] as int,
      endMinutes: json['endMinutes'] as int,
      days: ((json['days'] as List<dynamic>? ?? const [])
          .map((day) => day as int)
          .toSet()),
    );
  }

  String encode() => jsonEncode(toJson());
}

class ScheduleWindow {
  final int startMinutes;
  final int endMinutes;

  const ScheduleWindow({required this.startMinutes, required this.endMinutes});

  bool get isValid =>
      startMinutes >= 0 &&
      startMinutes < 1440 &&
      endMinutes >= 0 &&
      endMinutes < 1440 &&
      startMinutes != endMinutes;

  /// Handles windows that cross midnight (for example 22:00 -> 06:00).
  bool contains(DateTime time) {
    if (!isValid) return false;
    final current = time.hour * 60 + time.minute;
    if (startMinutes < endMinutes) {
      return current >= startMinutes && current < endMinutes;
    }
    return current >= startMinutes || current < endMinutes;
  }

  /// The end of the current window, or the start of the next one.
  DateTime nextBoundary(DateTime now) {
    final inWindow = contains(now);
    final targetMinutes = inWindow ? endMinutes : startMinutes;
    var target = DateTime(
      now.year,
      now.month,
      now.day,
      targetMinutes ~/ 60,
      targetMinutes % 60,
    );
    if (!target.isAfter(now)) {
      target = target.add(const Duration(days: 1));
    }
    return target;
  }
}
