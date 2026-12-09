# Platform setup, mapping and limitations

## Android

### Initialization
Automatic: the library manifest registers `PermissionKitInitProvider`, which runs before `Application.onCreate`, installs activity tracking and needs no code.
If you strip providers: call `PermissionKit.install(application)` in `Application.onCreate()`.
The dialogs are hosted by whichever `ComponentActivity` is current (via `ActivityResultRegistry.register(key, contract, callback)`, which needs no `onCreate` registration). `Activity`/`Fragment` never appear in the common API.

### Declare what you use (app manifest)
The library declares **no** dangerous permissions. A missing entry yields a `PermissionConfigurationError` and a `Failed` request.

| Library permission | Manifest entries / API behaviour |
|---|---|
| `FineLocation` | `ACCESS_FINE_LOCATION` **and** `ACCESS_COARSE_LOCATION` (both are requested together; required on Android 12+). "Approximate only" ⇒ Fine `Limited`, Coarse `Granted` |
| `CoarseLocation` | `ACCESS_COARSE_LOCATION` |
| `BackgroundLocation` | `ACCESS_BACKGROUND_LOCATION` (API 29+, always staged after foreground; API 30+ the system sends the user to Settings). Below 29 it equals foreground access |
| `Camera` / `Microphone` | `CAMERA` / `RECORD_AUDIO` |
| `Notifications` | `POST_NOTIFICATIONS` (API 33+). Below 33: only enabled/disabled is readable (disabled ⇒ `PermanentlyDenied`), cannot be requested, use `openSettings()` |
| `Photos` / `Videos` | API 34+: `READ_MEDIA_IMAGES`/`READ_MEDIA_VIDEO` + `READ_MEDIA_VISUAL_USER_SELECTED` (selected-only access ⇒ `Limited`); API 33: `READ_MEDIA_*`; ≤32: `READ_EXTERNAL_STORAGE` |
| `AudioMedia` | `READ_MEDIA_AUDIO` (33+), else `READ_EXTERNAL_STORAGE` |
| `Contacts` / `Calendar` | `READ_CONTACTS` / `READ_CALENDAR` |
| `Motion` | `ACTIVITY_RECOGNITION` (29+), always granted below |
| `BluetoothScan/Connect/Advertise` | API 31+: `BLUETOOTH_SCAN/CONNECT/ADVERTISE`. Below 31: Scan maps to `ACCESS_FINE_LOCATION`, others are install-time (Granted) |
| `SystemAlertWindow`, `ScheduleExactAlarms`, `ManageAllFiles` | `SYSTEM_ALERT_WINDOW`, `SCHEDULE_EXACT_ALARM` (31+), `MANAGE_EXTERNAL_STORAGE` (30+). **Special access**: the request opens the system Settings screen and the result is read when you return |
| `Speech` | Unsupported on Android (use `Microphone`) |

### Deriving NotDetermined / Denied / PermanentlyDenied
Not granted and never requested by us ⇒ `NotDetermined` (flag in `SharedPreferences`);
rationale should show ⇒ `Denied`; otherwise after we asked ⇒ `PermanentlyDenied`.

### Android limitations
* No change callback exists: changes are picked up on foreground (and after requests).
* If the user revokes a permission in Settings that was granted outside this library, it reads as `NotDetermined`, because we never recorded a request.
* Activity destroyed mid-dialog (rotation): the callback is lost; the request finishes with a fresh status read. Use `android:configChanges` or accept that the result may appear only after the next reconcile.
* Android 11+ "one-time" and auto-reset permissions appear as a `PermissionRevoked` on the next foreground.
* Reading Bluetooth adapter state can require `BLUETOOTH_CONNECT` on Android 12+. If access is missing or revoked while Bluetooth service monitoring is active, the service state is reported as `Unknown` instead of allowing the permission exception to crash the app.
* `Camera` service state means "not every camera is in use by another app"; it is not a hardware kill-switch.

## iOS

### Info.plist (a missing key makes iOS **crash** on request; the library blocks the request and reports `MissingInfoPlistKey`)

| Permission | Key |
|---|---|
| Fine/Coarse location | `NSLocationWhenInUseUsageDescription` |
| Background location | + `NSLocationAlwaysAndWhenInUseUsageDescription` (and `UIBackgroundModes: location` only if you actually track in background) |
| Precise location upgrade (optional) | `NSLocationTemporaryUsageDescriptionDictionary` + `IosOptions.preciseLocationPurposeKey` |
| Camera / Microphone | `NSCameraUsageDescription` / `NSMicrophoneUsageDescription` |
| Photos / Videos | `NSPhotoLibraryUsageDescription` |
| Contacts | `NSContactsUsageDescription` |
| Calendar | `NSCalendarsFullAccessUsageDescription` (iOS 17+) / `NSCalendarsUsageDescription` |
| Speech | `NSSpeechRecognitionUsageDescription` |
| Motion | `NSMotionUsageDescription` |
| Bluetooth | `NSBluetoothAlwaysUsageDescription` |
| Notifications | none |

### State mapping
| Framework | Mapping |
|---|---|
| CoreLocation | WhenInUse/Always + full accuracy ⇒ Fine `Granted`; on iOS 14+, reduced accuracy ⇒ Fine `Limited`, Coarse `Granted`; Background only with `Always`; denied ⇒ `PermanentlyDenied`; restricted ⇒ `Restricted` |
| AVFoundation / Contacts / Speech / Motion | authorized ⇒ Granted, denied ⇒ PermanentlyDenied, restricted ⇒ Restricted (iOS 18 limited contacts ⇒ Limited) |
| Photos | `.limited` ⇒ `Limited` |
| UserNotifications | provisional ⇒ `Limited`, ephemeral ⇒ `Granted` |
| EventKit | full access ⇒ Granted, write-only ⇒ Limited |
| CoreBluetooth | one authorization covers Scan/Connect/Advertise |
| Android-only permissions | `Unsupported` |

### iOS limitations
* **"Always" location** can be requested only once, as an upgrade after "When in use", and the delegate may not fire if the user keeps "While Using". The library detects the system alert by watching the app resign/become active and returns when it is dismissed; if no alert appears within ~1.2 s it assumes none was shown. This is a heuristic.
* Once a permission was asked, iOS never prompts again: use `openSettings()`.
* Changing a permission in Settings may terminate the app on some iOS versions; state is re-read on relaunch.
* CoreMotion has no request API; the first activity query raises the prompt.
* Bluetooth service state is `Unknown` until Bluetooth permission is decided (touching the manager earlier would prompt). A Bluetooth permission request waits up to 30 seconds for an authorization callback, then returns the latest status rather than blocking later queued requests indefinitely.
* iOS 14-only Photos access-level and precise-location APIs are guarded; older iOS versions use the legacy Photos APIs and treat location authorization as full accuracy.
* Foreground = `WillEnterForeground`; system alerts (permission dialogs) do not count as backgrounding.
* The iOS 17 calendar API and iOS 18 contacts status require a recent Xcode SDK.

## Opening settings

`manager.openSettings(target)` is common code; the platform delegate picks the screen.

| Target | Android | iOS |
|---|---|---|
| `App` | App details page | App page in Settings |
| `Notifications` / `ForPermission(Notifications)` | Per-app notification settings | Notification settings (iOS 16+), else app page |
| `ForPermission(SystemAlertWindow / ScheduleExactAlarms / ManageAllFiles)` | Dedicated special-access screen | App page |
| `ForPermission(other)` | App details page (user taps Permissions) | App page (the toggle is listed there) |
| `ForService(Location / Bluetooth / Nfc)` | Location / Bluetooth / NFC settings | **Not possible**, returns `false` |
| `ForService(Camera)` | App details page | returns `false` |

If a dedicated Android screen does not exist on a device (some OEM builds), it falls back to the app details page.
It returns `false` only if nothing could be launched, so show your own instructions in that case.
After the user returns, the foreground reconciliation emits the transition event (`cause = AppForeground`).
