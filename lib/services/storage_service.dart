import 'package:shared_preferences/shared_preferences.dart';

class StorageService {
  static const String _keyOnboardingComplete = 'onboarding_complete';
  static const String _keyAppPickerShowSystem = 'app_picker_show_system';
  static const String _keyAppPickerCategory = 'app_picker_category';

  Future<void> setOnboardingComplete(bool complete) async {
    final prefs = await SharedPreferences.getInstance();
    await prefs.setBool(_keyOnboardingComplete, complete);
  }

  Future<bool> isOnboardingComplete() async {
    final prefs = await SharedPreferences.getInstance();
    return prefs.getBool(_keyOnboardingComplete) ?? false;
  }

  Future<void> saveAppPickerPreferences({
    required bool showSystemApps,
    required String category,
  }) async {
    final prefs = await SharedPreferences.getInstance();
    await prefs.setBool(_keyAppPickerShowSystem, showSystemApps);
    await prefs.setString(_keyAppPickerCategory, category);
  }

  Future<({bool showSystemApps, String category})>
  getAppPickerPreferences() async {
    final prefs = await SharedPreferences.getInstance();
    return (
      showSystemApps: prefs.getBool(_keyAppPickerShowSystem) ?? false,
      category: prefs.getString(_keyAppPickerCategory) ?? 'all',
    );
  }

  Future<void> clearAll() async {
    final prefs = await SharedPreferences.getInstance();
    await prefs.clear();
  }
}
