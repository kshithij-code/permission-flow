# Usage guide

This guide covers the provider-based public API in `permissions-core` and optional `permissions-compose` helpers. Select a separate
family artifact for each native permission family used by your app. For Android manifest merging and the host-owned iOS `Info.plist`
keys, see the [platform guide](PLATFORMS.md).

## 1. Add the module and configure the platform

Add core plus only the permission-family artifacts your app uses. In this example the app requests location and camera permissions;
add or remove providers and dependencies together:

```kotlin
commonMain.dependencies {
    implementation(project(":permissions-core"))
    implementation(project(":permissions-location"))
    implementation(project(":permissions-camera"))
    // Optional, when using the Compose helpers:
    implementation(project(":permissions-compose"))
}
```

For a published release, use `io.github.kshithij-code:permissions-core:0.1.1` and the matching `permissions-<family>:0.1.1` artifact.
The current family artifacts are `permissions-location`, `permissions-camera`, `permissions-microphone`, `permissions-notifications`,
`permissions-photos`, `permissions-videos`, `permissions-audio-media`, `permissions-contacts`, `permissions-calendar`,
`permissions-speech`, `permissions-motion`, `permissions-bluetooth`, `permissions-system-alert-window`, `permissions-exact-alarms`,
and `permissions-all-files`. The optional Compose artifact is `io.github.kshithij-code:permissions-compose:0.1.1`.

Core contains shared permission models, request planning and coordination, lifecycle handling, and the provider SPI; it does not
include native handlers for every family. If an app requests a permission for which it has not supplied a provider, its result is
`Unsupported`. Declare the native configuration for each selected family:

* Android: add the required `<uses-permission>` entries to the app manifest. The library does not declare dangerous permissions
  in core; selected Android family artifacts contribute their own manifest declarations, which Gradle merges into the app. Check the
  [platform guide](PLATFORMS.md#android) for family-specific entries.
* iOS: add each selected family's required usage-description key to the host app's `Info.plist`. These strings are always the app
  developer's responsibility: a library artifact cannot insert them into an app's property list. A missing key is reported as a
  configuration error before a request is made.

Android initialization is automatic through the core library `ContentProvider`; if your app removes that provider, call
`PermissionKit.install(application)` from `Application.onCreate()`.

See [Android setup and permission mapping](PLATFORMS.md#android) and [iOS setup and permission mapping](PLATFORMS.md#ios).

## 2. Create and own a manager

`PermissionManager` is the entry point. Pass one provider instance per selected family. The manager owns the providers and closes them
when you close the manager:

```kotlin
val manager = PermissionManager.create(
    providers = listOf(LocationPermissionProvider(), CameraPermissionProvider()),
    config = PermissionManagerConfig(reconcileOnForeground = true),
)
```

Every `create()` call creates an independent manager with its own permission/group/service state and event stream; create it in an
application or dependency-injection scope and close it when that owner is finished. There is no implicit all-family default manager;
you choose the native handlers explicitly.

`PermissionManagerConfig` controls custom permission dependencies, foreground reconciliation, event buffer capacity, and iOS request
options. See [configuration](#9-configuration) below.

## 3. Register permissions and read state

Register permissions when you want their state tracked before or independently of a request:

```kotlin
scope.launch {
    manager.register(setOf(Permission.Camera, Permission.Microphone)).join()
    manager.observe(Permission.Camera).collect { result ->
        // The current known state, followed by distinct changes.
    }
}
```

Registration reads current platform status and makes the permissions available in `manager.states`. It does **not** show a prompt.
The registration call returns a `Job`; call `join()` when subsequent work must wait for that read. Calling `request()` also registers
any requested permissions automatically, so explicit registration is optional for request-only flows.

Read state in three ways:

| API | Use |
|---|---|
| `manager.states` | `StateFlow<Map<Permission, PermissionResult>>` containing all currently registered permission states; use as the source of truth |
| `manager.snapshot()` | Immediate copy of the current permission-state map |
| `manager.observe(permission)` | `Flow<PermissionResult>` for one registered permission; emits its known current value and distinct later changes |

`observe(permission)` emits nothing until that permission has a known state, so register it first or call `request()`. No polling or
manual refresh is needed for normal use: state is reconciled after requests, on app foreground, and on supported native callbacks.
`reconcileNow()` is available for advanced/manual refreshes.

Call `unregister(permissions)` when no longer tracking permissions. A permission still used by a registered group remains registered.
`unregisterGroup(name)` stops tracking the group's aggregate state but leaves its member permissions registered; call
`unregister(permissions)` separately to remove members that are no longer needed. Both operations return a `Job`.

## 4. Request access

Requests are suspending operations. Invoke them from a coroutine, typically in response to a user action, and decide in app code what
to do with the result:

```kotlin
scope.launch {
    val result = manager.request(Permission.Camera)
    when {
        result.isGranted -> startCameraFeature()
        result.error != null -> showRequestError(result.error.message)
        else -> explainWhyCameraIsNeeded()
    }
}
```

The single-permission overload returns `PermissionRequestResult` with the request ID, permission, resulting state, outcome, and
optional `PermissionError`. `isGranted` is true for `Granted` and `Limited`. `RequestOutcome.Completed` means the platform request
finished; it does not mean access was granted. Inspect `state` / `isGranted` for access and `error` for configuration or platform
failures.

Request multiple permissions together:

```kotlin
val result = manager.request(
    permissions = setOf(Permission.Camera, Permission.Microphone),
    onlyMissing = true,
)

if (result.partiallyGranted) {
    useAvailableFeatures(result.granted)
    explainMissingFeatures(result.notGranted)
}
```

`PermissionBatchResult.results` contains a result for each requested permission; `granted`, `notGranted`, `allGranted`, and
`partiallyGranted` are convenience summaries. `allGranted` is false for an empty batch. By default, `onlyMissing = true` skips
permissions that already have access, including limited access. Set it to false if a limited result should be requested again; a
fully granted permission is still not prompted again.

Requests are serialized so native prompts do not overlap. Concurrent callers requesting the same permission join the in-flight
request instead of opening a second prompt. If the caller cancels while queued and no other caller is waiting, that queued request
can be skipped. An OS prompt already in progress cannot be dismissed by coroutine cancellation; the result is still reconciled.

### Request outcomes

`RequestOutcome` distinguishes the processing result from the permission state:

| Outcome | Meaning |
|---|---|
| `Completed` | The native request completed; access may still be denied or limited |
| `AlreadyGranted` | No prompt was needed because the permission already met the request's skip condition |
| `Unsupported` | The permission does not exist on the current platform |
| `DependencyNotSatisfied` | A required prerequisite was not granted |
| `Failed` | The request could not be completed; inspect `error` |
| `Cancelled` | The request was cancelled or the manager was closed |

Common `PermissionErrorKind` values include missing Android manifest entries, missing iOS Info.plist keys, no current Android
activity, platform failures, unsatisfied dependencies, a closed manager, and unsupported permissions. Configuration errors are also
published as `PermissionConfigurationError` events.

## 5. Groups and dependencies

Use a `PermissionGroup` to describe capabilities that have required and optional permissions and to observe their aggregate state:

```kotlin
val captureGroup = PermissionGroup(
    name = "capture",
    required = setOf(Permission.Camera),
    optional = setOf(Permission.Microphone, Permission.Photos),
)

scope.launch {
    manager.register(captureGroup).join()
    manager.observeGroup(captureGroup.name).collect { state ->
        if (state.requiredSatisfied) enableCapture()
    }
}

scope.launch {
    val requiredOnly = manager.request(captureGroup, includeOptional = false)
}
```

Registering a group registers and reads its members, but never requests them. `request(group)` includes optional members by default;
set `includeOptional = false` to request only required permissions. Group requests otherwise have the same `onlyMissing` behavior as
batch requests.

`GroupState.status` is `Undetermined`, `Denied`, `PartiallyGranted`, or `FullyGranted`. `requiredSatisfied` and `missingRequired`
describe required members separately from the aggregate status. `Limited` counts as access for required members, but only fully
`Granted` supported members produce `FullyGranted`. Members unsupported on the current platform are ignored when aggregating the
group; an all-unsupported group remains `Undetermined`.

Dependencies stage requests so prerequisites are requested before the permissions that need them. Platform defaults include
background-location prerequisites. Add or override rules with `PermissionManagerConfig.dependencies`:

```kotlin
val config = PermissionManagerConfig(
    dependencies = mapOf(
        Permission.BackgroundLocation to listOf(
            Dependency(Permission.FineLocation, Permission.CoarseLocation),
        ),
    ),
)
```

Each `Dependency(anyOf = ...)` rule means at least one listed alternative must have access. A permission may have multiple rules,
and each rule must be satisfied. For a key present in the config, its list replaces that permission's platform-default rules. Cyclic
rules are rejected when creating the manager. The platform-specific defaults are described in [the architecture guide](ARCHITECTURE.md#7-request-coordination).

## 6. Observe events and state changes

`manager.events` is a hot `SharedFlow<PermissionEvent>` with no replay. Start collecting before the operation whose events you need;
late collectors do not receive past events. Its configurable buffer is bounded and drops the oldest undelivered values under
pressure, so events are notifications, not durable storage. Always use `states`, `groupStates`, and `serviceStates` to recover the
latest truth.

```kotlin
scope.launch {
    manager.events.collect { event ->
        when (event) {
            is PermissionPermanentlyDenied -> showSettingsAction(event.permission)
            is PermissionRevoked -> disableFeature(event.permission)
            is PermissionGranted -> if (event.cause == ChangeCause.AppForeground) refreshFeature(event.permission)
            is GroupFullyGranted -> startFeature(event.groupName)
            is DeviceServiceDisabled -> explainServiceDisabled(event.service)
            is PermissionConfigurationError -> reportConfigurationProblem(event.error)
            else -> Unit
        }
    }
}
```

Permission transition events include `previous`, `current`, `cause`, and (for request-caused transitions) `requestId`. Initial
registration is represented by `InitialSnapshot`, not a transition. A state change is emitted once using its most specific event
type; `PermissionStatusChanged` is the catch-all. Group transition events report the new aggregate state and member states; their
catch-all is `GroupStatusChanged`.

The event families are:

| Events | Meaning |
|---|---|
| `InitialSnapshot` | Baseline state after registering permissions or groups; not a transition |
| `PermissionGranted`, `PermissionDenied`, `PermissionPermanentlyDenied`, `PermissionLimited`, `PermissionRevoked`, `PermissionRestored`, `PermissionStatusChanged` | Permission state transitions |
| `GroupFullyGranted`, `GroupPartiallyGranted`, `GroupDenied`, `GroupStatusChanged` | Aggregate group transitions |
| `PermissionRequestStarted`, `PermissionRequestCompleted`, `PermissionRequestCancelled`, `PermissionRequestFailed` | Request lifecycle |
| `AppReturnedToForeground`, `AppEnteredBackground` | App lifecycle |
| `DeviceServiceEnabled`, `DeviceServiceDisabled` | Known device-service transitions |
| `PermissionConfigurationError` | Platform configuration or status-read issue |

Events are emitted after the state registry is updated, but can be missed if nobody is collecting or a slow collector falls behind
the buffer. See [event semantics and delivery guarantees](ARCHITECTURE.md#4-event-semantics).

### Permission states

| `PermissionResult` | Meaning |
|---|---|
| `NotDetermined` | No decision has been recorded yet |
| `Granted` | Full access is available |
| `Limited` | Some access is available (for example, selected photos or reduced location accuracy) |
| `Denied` | Access is denied and the platform may still allow a prompt |
| `PermanentlyDenied` | The platform will not show another prompt; offer a Settings route where appropriate |
| `Restricted` | The OS or policy prevents access |
| `Unsupported` | This permission is not available on the current platform |

Use `hasAccess` when either `Granted` or `Limited` is sufficient. `canRequestAgain` identifies `NotDetermined` and `Denied`, but
platform behavior differs; consult [state mapping](PLATFORMS.md#ios) and the Android notes before deciding whether to show a prompt.

### Handle revocation safely

When a user removes access in system Settings, the manager re-reads the permission state when the app returns to foreground and may
emit `PermissionRevoked` (with `cause = AppForeground`). The event is a notification for your app; it does not automatically stop
camera capture, location updates, or other work your app started with that permission. Stop or release the protected resource as
soon as access is lost, and gate future operations on the latest state. On Android, permission can also change between checking the
state and calling a protected API, so catch `SecurityException` at the point where your app uses that API and shut down the operation
gracefully.

```kotlin
when (event) {
    is PermissionRevoked -> stopFeatureUsing(event.permission)
    else -> Unit
}
```

Permission providers check access through platform permission APIs rather than opening the protected resource. Android Bluetooth
service monitoring reports `Unknown` if a permission-gated adapter read fails. A permission family without a selected provider is
`Unsupported`; do not add every family module unless the app uses those capabilities.

## 7. Monitor device services

Permission access and device-service state are different. For example, location permission can be granted while the device's
location service is disabled. Start service monitoring separately:

```kotlin
scope.launch {
    manager.monitorServices(setOf(DeviceService.Location, DeviceService.Bluetooth)).join()
}

scope.launch {
    manager.serviceStates.collect { services ->
        val locationState = services[DeviceService.Location]
    }
}
```

`monitorServices()` reads the initial state, subscribes to platform changes, and refreshes on app foreground. Stop watching selected
services with `stopMonitoringServices(services)`. `serviceStates` is the current map. `ServiceState` can be `Enabled`, `Disabled`,
`Unknown`, or `Unsupported`; events are emitted only for known (`Enabled` / `Disabled`) changes. Some service checks are limited or
unsupported on a platform. In particular, if Android Bluetooth monitoring cannot read the adapter state because `BLUETOOTH_CONNECT`
is missing or revoked, it reports `Unknown`; see [device-service behavior](ARCHITECTURE.md#9-device-services).

## 8. Send the user to Settings

The library does not show rationale dialogs or navigate automatically. Your app should explain why a setting is needed and invoke
`openSettings()` from an appropriate user action:

```kotlin
val opened = manager.openSettings(SettingsTarget.ForPermission(Permission.Camera))
if (!opened) showManualSettingsInstructions()
```

Targets are `App`, `Notifications`, `ForPermission(permission)`, and `ForService(service)`. The operating system may only offer the
app's settings page rather than a specific permission toggle. If the user returns to the app, foreground reconciliation refreshes
the state and emits any transition; no explicit refresh is normally needed. `reconcileOnForeground = false` disables that automatic
permission and service refresh. See [the platform settings table](PLATFORMS.md#opening-settings) for per-target behavior.

## 9. Configuration

```kotlin
val config = PermissionManagerConfig(
    dependencies = emptyMap(),
    reconcileOnForeground = true,
    eventBufferCapacity = 64,
    ios = IosOptions(
        notificationOptions = setOf(IosNotificationOption.Alert, IosNotificationOption.Badge),
        preciseLocationPurposeKey = null,
    ),
)
val manager = PermissionManager.create(
    providers = listOf(LocationPermissionProvider(), NotificationsPermissionProvider()),
    config = config,
)
```

* `dependencies` adds or overrides platform dependency rules per permission.
* `reconcileOnForeground` controls automatic permission and service refresh when the app returns to foreground.
* `eventBufferCapacity` sets the event `SharedFlow`'s extra buffer capacity. Events remain non-replaying and may be dropped if a
  collector is too slow.
* `ios.notificationOptions` selects which notification authorization options to request.
* `ios.preciseLocationPurposeKey` optionally requests temporary full location accuracy. The key must exist in
  `NSLocationTemporaryUsageDescriptionDictionary`; otherwise leave this unset. See the [iOS plist table](PLATFORMS.md#ios).

Configuration is applied to the selected provider instances when `create` constructs the manager.

## 10. Compose helpers

The optional `permissions-compose` module collects manager state in Compose. These helpers show no UI and do not register or request
permissions for you:

```kotlin
@Composable
fun CameraPermissionContent(manager: PermissionManager) {
    val camera by rememberPermissionState(manager, Permission.Camera)
    val allStates by rememberPermissionStates(manager)

    PermissionEventEffect(manager) { event ->
        // React to transitions, such as a permission being revoked.
    }

    when (camera) {
        PermissionResult.Granted, PermissionResult.Limited -> CameraContent()
        null -> LoadingContent() // Not registered yet.
        else -> PermissionExplanation()
    }
}
```

`rememberPermissionState` returns nullable state until the permission is known; `rememberPermissionStates` collects the full map,
and `rememberGroupState` collects one nullable group state. `PermissionEventEffect` collects events only while in composition and
uses the latest callback. Register or request permissions through the manager as needed. The manager itself should outlive a screen
if it is shared elsewhere; close it only from the owner that created it.

## 11. Available permissions

`Permission.all` lists the library's permission identifiers:

* Location: `FineLocation`, `CoarseLocation`, `BackgroundLocation`
* Capture and media: `Camera`, `Microphone`, `Photos`, `Videos`, `AudioMedia`
* Personal data and sensors: `Contacts`, `Calendar`, `Speech`, `Motion`
* Connectivity: `BluetoothScan`, `BluetoothConnect`, `BluetoothAdvertise`
* Special Android access: `SystemAlertWindow`, `ScheduleExactAlarms`, `ManageAllFiles`
* Notifications: `Notifications`

Not every permission is available on every platform. Unsupported permissions return `PermissionResult.Unsupported` rather than
being requested. The exact platform and OS-version mapping is maintained in the [platform guide](PLATFORMS.md).

## 12. Close and cleanup

Call `close()` on a manager when its owner is finished. This cancels its manager scope and releases provider and platform
observers/resources; queued work is cancelled. Each manager has a single owner and uses only the providers passed to its `create`
call. Create the manager in an application or dependency-injection scope if multiple screens share it.