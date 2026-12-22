# Platform setup, family mapping and limitations

Each family is an opt-in artifact that depends on `permissions-core`. Include the module for every permission family the app uses;
the core artifact has no implicit all-family native delegate. Without a selected provider, a permission resolves as `Unsupported`.

## Android

### Initialization
Automatic: the library manifest registers `PermissionKitInitProvider`, which runs before `Application.onCreate`, installs activity tracking and needs no code.
If you strip providers: call `PermissionKit.install(application)` in `Application.onCreate()`.
The dialogs are hosted by whichever `ComponentActivity` is current (via `ActivityResultRegistry.register(key, contract, callback)`, which needs no `onCreate` registration). `Activity`/`Fragment` never appear in the common API.

### Declare what you use (app manifest)
`permissions-core` does not declare family permissions. Each selected Android artifact contributes its applicable `<uses-permission>`
entries through its library manifest; Android Gradle Plugin merges those entries into the host app. Review the merged manifest and
the module list whenever changing the selected families. Missing required entries are reported as `PermissionConfigurationError`.

| Artifact | Permissions / Android behavior |
|---|---|
| `permissions-location` | `FineLocation`: `ACCESS_FINE_LOCATION` and `ACCESS_COARSE_LOCATION` requested together; approximate-only ⇒ Fine `Limited`, Coarse `Granted`. `CoarseLocation`: `ACCESS_COARSE_LOCATION`. `BackgroundLocation`: `ACCESS_BACKGROUND_LOCATION` (API 29+, staged after foreground); below API 29 it follows foreground access. |
| `permissions-camera` | `CAMERA` |
| `permissions-microphone` | `RECORD_AUDIO` |
| `permissions-notifications` | `POST_NOTIFICATIONS` (API 33+). Below API 33, enabled/disabled is readable but not requestable; disabled reports `PermanentlyDenied`. |
| `permissions-photos` / `permissions-videos` | API 34+: `READ_MEDIA_IMAGES` / `READ_MEDIA_VIDEO` with `READ_MEDIA_VISUAL_USER_SELECTED` (selected-only ⇒ `Limited`); API 33: `READ_MEDIA_*`; API 32 and below: `READ_EXTERNAL_STORAGE`. |
| `permissions-audio-media` | `READ_MEDIA_AUDIO` (API 33+), otherwise `READ_EXTERNAL_STORAGE`. |
| `permissions-contacts` / `permissions-calendar` | `READ_CONTACTS` / `READ_CALENDAR`. |
| `permissions-motion` | `ACTIVITY_RECOGNITION` (API 29+), always granted below API 29. |
| `permissions-bluetooth` | API 31+: `BLUETOOTH_SCAN`, `BLUETOOTH_CONNECT`, `BLUETOOTH_ADVERTISE`; below API 31, Scan uses `ACCESS_FINE_LOCATION` and Connect/Advertise are install-time grants. The module limits its legacy location declaration to API 30. |
| `permissions-system-alert-window` | `SYSTEM_ALERT_WINDOW`; special access opens Settings and is re-read when the user returns. Below API 23 it is treated as granted. |
| `permissions-exact-alarms` | `SCHEDULE_EXACT_ALARM` (API 31+); special access opens Settings. Below API 31 it is treated as granted. |
| `permissions-all-files` | `MANAGE_EXTERNAL_STORAGE` (API 30+); special access opens Settings. Older Android versions use legacy storage permissions. |
| `permissions-speech` | Unsupported on Android; use `permissions-microphone` for recording permission. |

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

### Host app `Info.plist`

Only add the keys for selected families. These usage-description strings must be supplied by the host app developer in the app's
`Info.plist`; Swift/Kotlin library modules cannot insert them automatically. iOS may terminate the app if a protected API is requested
without its required key, so providers validate configuration and report `MissingInfoPlistKey` before requesting.

| Artifact | Permission family | Host-app key(s) |
|---|---|---|
| `permissions-location` | Fine / Coarse location | `NSLocationWhenInUseUsageDescription` |
| `permissions-location` | Background location | Plus `NSLocationAlwaysAndWhenInUseUsageDescription`; add `UIBackgroundModes: location` only if tracking in the background. |
| `permissions-location` | Optional temporary full-accuracy upgrade | `NSLocationTemporaryUsageDescriptionDictionary` entry matching `IosOptions.preciseLocationPurposeKey`. |
| `permissions-camera` | Camera | `NSCameraUsageDescription` |
| `permissions-microphone` | Microphone | `NSMicrophoneUsageDescription` |
| `permissions-photos` / `permissions-videos` | Photo/video library | `NSPhotoLibraryUsageDescription` |
| `permissions-contacts` | Contacts | `NSContactsUsageDescription` |
| `permissions-calendar` | Calendar | `NSCalendarsFullAccessUsageDescription` (iOS 17+) or `NSCalendarsUsageDescription` on earlier iOS. |
| `permissions-speech` | Speech recognition | `NSSpeechRecognitionUsageDescription` |
| `permissions-motion` | Motion | `NSMotionUsageDescription` |
| `permissions-bluetooth` | Bluetooth | `NSBluetoothAlwaysUsageDescription` |
| `permissions-notifications` | Notifications | No usage-description key. |
| `permissions-audio-media` and Android-only special-access artifacts | Unsupported on iOS | No key; the provider reports `Unsupported`. |

### State mapping
| Framework | Mapping |
|---|---|
| CoreLocation (`permissions-location`) | WhenInUse/Always + full accuracy ⇒ Fine `Granted`; on iOS 14+, reduced accuracy ⇒ Fine `Limited`, Coarse `Granted`; Background only with `Always`; denied ⇒ `PermanentlyDenied`; restricted ⇒ `Restricted` |
| AVFoundation / Contacts / Speech / Motion | authorized ⇒ Granted, denied ⇒ PermanentlyDenied, restricted ⇒ Restricted (iOS 18 limited contacts ⇒ Limited) |
| Photos | `.limited` ⇒ `Limited` |
| UserNotifications | provisional ⇒ `Limited`, ephemeral ⇒ `Granted` |
| EventKit | full access ⇒ Granted, write-only ⇒ Limited |
| CoreBluetooth | one authorization covers Scan/Connect/Advertise |
| Android-only permissions | `Unsupported` |

### iOS limitations
* **"Always" location** can be requested only as an upgrade after "When in use". A request waits for the location authorization callback; on systems where the authorization does not change, it returns after the provider's bounded wait and reports the latest status.
* Once a permission was asked, iOS never prompts again: use `openSettings()`.
* Changing a permission in Settings may terminate the app on some iOS versions; state is re-read on relaunch.
* CoreMotion has no request API; the first activity query raises the prompt.
* The selected `permissions-bluetooth` provider reports Bluetooth service state as `Unknown` until authorization is decided; it does not instantiate the native manager early. A Bluetooth permission request waits up to 30 seconds for an authorization callback.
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
