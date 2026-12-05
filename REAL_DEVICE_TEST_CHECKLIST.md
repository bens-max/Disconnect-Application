# Physical-device validation checklist

Use at least one Samsung device and, where available, devices from Xiaomi,
Oppo/Realme, Vivo, and Huawei. Emulator results do not establish behavior for
OEM launchers, background managers, or customized accessibility settings.
Record device model, Android version/API, OEM firmware version, app build, and
whether exact alarms and battery optimization are allowed.

## Before testing

- [ ] Install the debug build and confirm the visible app name is Disconnect.
- [ ] Open Blocking health and verify notification, accessibility, battery, and
  exact-alarm statuses match Android Settings.
- [ ] Deny and re-grant notification permission on Android 13+; confirm the
  checklist refreshes when returning to the app.
- [ ] Deny exact-alarm access where supported; verify the health screen explains
  reduced schedule accuracy and links to the app's alarm settings.
- [ ] Disable and re-enable Disconnect's accessibility service; verify the app
  reports blocking inactive while the service is off.

## Accessibility, allowlists, and emergency access

- [ ] Select one ordinary launchable app and verify opening it returns to Home.
- [ ] In whole-device mode, open the OEM home launcher, Settings, each enabled
  keyboard/IME, the default dialer, and the emergency-call screen. None should
  be blocked or cause a relock loop.
- [ ] Verify a user-permitted app remains accessible in whole-device mode.
- [ ] Turn the screen off and back on during a whole-device session. Verify the
  device relocks, then verify Home, Settings, keyboard selection, and emergency
  calling remain reachable.
- [ ] Do not place an actual emergency call as part of testing. Use the
  emergency dialer screen only, or follow the carrier/OEM's documented test
  procedure.

## Schedules, alarms, sleep, and recovery

- [ ] Save at least two weekly schedule windows on different days, including
  one that crosses midnight (for example Monday 22:00–Tuesday 06:00).
- [ ] Verify each window's start and end, including the after-midnight portion,
  and confirm touching boundaries do not create an unintended gap or overlap.
- [ ] Edit and delete one window; verify the remaining windows persist. Delete
  the last one and verify schedule state and alarms are cleared.
- [ ] With exact alarms allowed, let the device enter deep sleep across a
  schedule boundary and a short one-shot expiry. Verify the service and
  notification reconcile on wake.
- [ ] Repeat with exact alarms denied. Verify the app remains honest about
  reduced accuracy and the boundary eventually reconciles.
- [ ] Change the device time and time zone; verify the next boundary is
  recalculated without losing any saved window.
- [ ] Reboot during a one-shot session and during a multi-window schedule.
  Verify unexpired one-shot time is preserved and every schedule is restored.
- [ ] Update the app over an existing installation with the same application
  ID; verify saved selections, permitted apps, and schedules remain available.

## OEM battery behavior and force-stop

- [ ] Test with Android battery optimization enabled, then with the OEM's
  unrestricted/background/autostart options enabled. Record any warnings and
  whether scheduled boundaries are delayed.
- [ ] Check the OEM's app-launch manager, sleeping-app list, and background
  restriction pages; record device-specific setup instructions for support.
- [ ] Force-stop Disconnect from Android Settings. Confirm Android prevents
  automatic recovery until the user opens the app again; after reopening,
  verify the UI reconciles state and restores only still-valid sessions.
- [ ] Observe the notification while a schedule is outside its window. Confirm
  no persistent foreground-service notification remains; during a blocking
  window confirm the notification appears and is removed at the end.

## Results

| Device / OS / OEM | Exact alarms | Battery mode | Pass/fail and notes |
| --- | --- | --- | --- |
|  |  |  |  |
|  |  |  |  |
