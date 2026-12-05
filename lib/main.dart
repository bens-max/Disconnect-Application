import 'package:material_ui/material_ui.dart';
import 'screens/timer_screen.dart';
import 'screens/active_lock_screen.dart';
import 'services/storage_service.dart';
import 'services/native_service.dart';
import 'screens/onboarding_screen.dart';

void main() async {
  WidgetsFlutterBinding.ensureInitialized();

  await NativeService.initialize();

  final storageService = StorageService();
  final onboardingComplete = await storageService.isOnboardingComplete();

  runApp(FocusBlockerApp(onboardingComplete: onboardingComplete));
}

class FocusBlockerApp extends StatelessWidget {
  final bool onboardingComplete;
  final BlockingStatus? initialStatus;

  const FocusBlockerApp({
    super.key,
    this.onboardingComplete = true,
    this.initialStatus,
  });

  @override
  Widget build(BuildContext context) {
    return MaterialApp(
      title: 'Disconnect',
      debugShowCheckedModeBanner: false,
      localizationsDelegates: GlobalMaterialLocalizations.delegates,
      supportedLocales: kMaterialSupportedLanguages
          .map(Locale.new)
          .toList(growable: false),
      theme: ThemeData(
        brightness: Brightness.dark,
        primaryColor: const Color(0xFFBB86FC),
        scaffoldBackgroundColor: const Color(0xFF121212),
        colorScheme: const ColorScheme.dark(
          primary: Color(0xFFBB86FC),
          secondary: Color(0xFF03DAC6),
          surface: Color(0xFF1E1E1E),
        ),
        useMaterial3: true,
        appBarTheme: const AppBarTheme(
          centerTitle: false,
          scrolledUnderElevation: 0,
        ),
        inputDecorationTheme: InputDecorationTheme(
          filled: true,
          fillColor: const Color(0xFF24242A),
          border: OutlineInputBorder(
            borderRadius: BorderRadius.all(Radius.circular(18)),
            borderSide: BorderSide.none,
          ),
        ),
        cardTheme: CardThemeData(
          color: const Color(0xFF1E1E26),
          elevation: 0,
          margin: EdgeInsets.zero,
          shape: RoundedRectangleBorder(
            borderRadius: BorderRadius.circular(20),
          ),
        ),
        elevatedButtonTheme: ElevatedButtonThemeData(
          style: ElevatedButton.styleFrom(
            elevation: 0,
            minimumSize: const Size.fromHeight(54),
            shape: RoundedRectangleBorder(
              borderRadius: BorderRadius.circular(18),
            ),
          ),
        ),
        snackBarTheme: SnackBarThemeData(
          behavior: SnackBarBehavior.floating,
          shape: RoundedRectangleBorder(
            borderRadius: BorderRadius.circular(14),
          ),
        ),
      ),
      home: !onboardingComplete
          ? const OnboardingScreen()
          : SessionGate(initialStatus: initialStatus),
    );
  }
}

class SessionGate extends StatefulWidget {
  final BlockingStatus? initialStatus;

  const SessionGate({super.key, this.initialStatus});

  @override
  State<SessionGate> createState() => _SessionGateState();
}

class _SessionGateState extends State<SessionGate> with WidgetsBindingObserver {
  BlockingStatus? _status;
  bool _loading = true;
  bool _refreshing = false;
  String? _error;

  @override
  void initState() {
    super.initState();
    _status = widget.initialStatus;
    WidgetsBinding.instance.addObserver(this);
    _refresh();
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.resumed) _refresh();
  }

  Future<void> _refresh() async {
    if (_refreshing) return;
    _refreshing = true;
    final status = await NativeService.getBlockingStatus();
    if (!mounted) {
      _refreshing = false;
      return;
    }
    setState(() {
      _loading = false;
      if (status == null) {
        _error = 'Could not read the native blocking state.';
      } else {
        _status = status;
        _error = null;
      }
    });
    _refreshing = false;
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final status = _status;
    if (status == null) {
      return Scaffold(
        body: Center(
          child: Padding(
            padding: const EdgeInsets.all(24),
            child: Column(
              mainAxisSize: MainAxisSize.min,
              children: [
                Text(
                  _error ??
                      (_loading
                          ? 'Loading session…'
                          : 'Session state unavailable'),
                ),
                const SizedBox(height: 16),
                FilledButton(onPressed: _refresh, child: const Text('Retry')),
              ],
            ),
          ),
        ),
      );
    }
    return status.sessionConfigured
        ? const ActiveLockScreen()
        : const TimerScreen();
  }
}
