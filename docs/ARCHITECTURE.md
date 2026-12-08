# Architecture

## 1. The idea in one paragraph

Platform code only does two things: **read** a permission's state and **perform one native request**. Everything else
(deciding what changed, which event to emit, queueing, staging, groups) is common code. Every source of change funnels
through **one** function, so a transition is computed once and emitted once.

## 2. Component map

```
 Platform (androidMain / iosMain)            Common (commonMain)
 ┌──────────────────────────────┐
 │ PlatformPermissionDelegate   │◄──── status() / request(batch) / partition() / configurationError()
 │ AppLifecycleObserver         │────► Foreground / Background
 │ DeviceServiceMonitor         │────► state() / changes()
 └──────────────────────────────┘
          │ native callbacks, lifecycle, request results
          ▼
 ┌────────────────────────────────────────────────────────────────────────┐
 │ PermissionReconciliationEngine  (one Mutex = the ONLY writer of state) │
 │   compare observed vs registry → classify → registry.replace → emit    │
 └───────────┬───────────────────────────────┬────────────────────────────┘
             ▼                               ▼
   PermissionStateRegistry            PermissionEventDispatcher
   StateFlow<Map<Permission,Result>>  SharedFlow<PermissionEvent>
   (+ group states)                   (replay 0, buffer N, DROP_OLDEST)
             ▲
 PermissionRequestCoordinator ── FIFO queue → RequestPlanner (dependency stages) → delegate.request()
             ▲
 DefaultPermissionManager  ← the public PermissionManager API
```

| Spec item | Class | File |
|---|---|---|
| Platform observers | `PlatformPermissionDelegate`, `AppLifecycleObserver`, `DeviceServiceMonitor` | `internal/PlatformContracts.kt` |
| State registry | `PermissionStateRegistry`, `PermissionGroupRegistry` | `internal/Registries.kt` |
| Reconciliation engine | `PermissionReconciliationEngine` | `internal/ReconciliationEngine.kt` |
| Event dispatcher | `PermissionEventDispatcher` | `internal/Registries.kt` |
| Request coordinator | `PermissionRequestCoordinator`, `RequestPlanner` | `internal/RequestCoordinator.kt`, `RequestPlanner.kt` |
| Public API | `PermissionManager` (+ `DefaultPermissionManager`) | `PermissionManager.kt`, `internal/DefaultPermissionManager.kt` |

## 3. State model

`PermissionResult`: `NotDetermined, Granted, Limited, Denied, PermanentlyDenied, Restricted, Unsupported`.

* `hasAccess` = Granted or Limited. `canRequestAgain` = NotDetermined or Denied.
* **Android** derives NotDetermined/PermanentlyDenied (the OS doesn't expose them): see PLATFORMS.md.
* **iOS** maps every denial to `PermanentlyDenied` because iOS never re-prompts. So Android emits `PermissionDenied` on a first denial while iOS emits `PermissionPermanentlyDenied`. Handle both.

## 4. Event semantics

**Rule: exactly one event per permission transition**, chosen by the first matching row:

| Condition (previous → current) | Event |
|---|---|
| current = Limited | `PermissionLimited` |
| current = Granted, and earlier revoked in this manager's life | `PermissionRestored` |
| current = Granted | `PermissionGranted` |
| had access → lost it | `PermissionRevoked` |
| current = Denied | `PermissionDenied` |
| current = PermanentlyDenied | `PermissionPermanentlyDenied` |
| anything else (e.g. → Restricted) | `PermissionStatusChanged` (catch-all) |

Every transition event carries `permission, previous, current, cause, requestId?, timestampMillis`.
`cause` ∈ `Registration, Request, AppForeground, NativeCallback, Manual`.

**Initial snapshot vs transition.** Registering emits `InitialSnapshot` (no `previous` exists) and never a transition event.
Groups follow the same rule: registration is silent apart from the snapshot.

**Request events:** `PermissionRequestStarted → (transition events) → PermissionRequestCompleted`, or `…Cancelled` / `…Failed`.
**Lifecycle:** `AppReturnedToForeground`, `AppEnteredBackground`. **Services:** `DeviceServiceEnabled/Disabled`.
**Misconfiguration:** `PermissionConfigurationError` (missing manifest entry / Info.plist key, or a failed status read).

**Group events** (`GroupFullyGranted`, `GroupPartiallyGranted`, `GroupDenied`, `GroupStatusChanged`) are emitted when a group's
`GroupState` changes. `GroupStatus`: `FullyGranted` (all supported members Granted), `Denied` (no member has access, not all undetermined),
`Undetermined`, otherwise `PartiallyGranted`; `requiredSatisfied` is reported separately. Unsupported members are ignored.
Registering a group never requests anything.

## 5. Delivery guarantees

| Topic | Behaviour |
|---|---|
| Replay | **0.** A late collector sees nothing from the past. Read `states` / `groupStates` for current truth. |
| Buffer | `extraBufferCapacity = config.eventBufferCapacity` (default 64). |
| Overflow | `DROP_OLDEST`, emission is `tryEmit` and **never suspends the engine**. |
| Slow collector | The slowest collector determines buffer pressure; if it falls >N events behind it loses its oldest undelivered events. |
| Multiple subscribers | Supported, all get every event they are subscribed for. |
| Collector lifecycle | Hot stream; no events are held while nobody collects. Cancel your collector to unsubscribe. |
| Initial snapshot | Separate event type, only seen by collectors subscribed at registration time. |
| Ordering | Registry is updated **before** the events are emitted, so reading `states` inside a handler is never older than the event. |
| Durability | **None.** Nothing survives process death or a missed collection. On restart, registering re-reads the OS state. |

Recovery pattern: collect events for reactions, and treat `states` as the source of truth (e.g. `states.collect` in the UI layer).

## 6. Reconciliation: how states stay correct without polling

Triggers (all call the same engine):

1. `register` → read states, `InitialSnapshot`.
2. **App foreground** → `reconcileAll(AppForeground)` + service refresh. This is the universal fallback, and it also covers returning from Settings.
3. **Native callbacks** where they exist (iOS `locationManagerDidChangeAuthorization`, CoreBluetooth) → `reconcileOnly(...)`.
4. **After every request** → the delegate's fresh statuses are applied via `reconcile(observed, Request, requestId)`.
5. `reconcileNow()` (advanced, manual).

`applyLocked` (under the mutex): diff observed vs registry → classify → `registry.replace` → emit events → recompute groups → emit group events.
If nothing differs, **nothing is emitted**: this is what prevents duplicates.

**In-flight requests.** A native prompt makes the app pause/resume, which would otherwise trigger a foreground reconcile racing the
request. While a native request is in flight, foreground/native triggers only set `reconcileDeferred`; one `reconcileAll` runs when the request ends.
Request-caused changes therefore keep `cause = Request` and the right `requestId`.

## 7. Request coordination

```
request(set) → register (auto) → expand dependencies → under lock: classify each permission
   Unsupported → result immediately        AlreadyGranted (onlyMissing) → result immediately
   already queued/running → JOIN that request (no second prompt)
   else → add to a new QueuedRequest → FIFO channel
worker (single coroutine): for each dependency stage → for each native batch → delegate.request → engine.reconcile
```

* **Serialization:** one worker ⇒ never two native prompts at once.
* **Duplicates:** a `pending` map (permission → request) makes concurrent identical requests share one prompt.
* **Dependencies:** `Dependency(anyOf = [...])`. `RequestPlanner.expand` pulls in missing prerequisites; `stages` layers them topologically; a
  stage only runs if its prerequisites now have access, otherwise the result is `DependencyNotSatisfied`.
  Defaults come from the platform delegate (Android: Background→Fine|Coarse only on API 29+; iOS: always) and can be extended via `PermissionManagerConfig.dependencies`.
  Cycles are rejected at `create()`.
* **Batching:** `delegate.partition(stage)`. Android: all runtime permissions in one system dialog, each Settings-based permission alone.
  iOS: permissions sharing one native authorization together (Fine+Coarse; Photos+Videos; the Bluetooth trio), everything else one by one.
* **Partial grants:** each permission gets its own `PermissionRequestResult`; `PermissionBatchResult.granted / notGranted / partiallyGranted`.
* **Cancellation:**
  * cancelled while queued and nobody else waits → skipped (`PermissionRequestCancelled(whileInFlight=false)`).
  * cancelled in flight → the OS prompt cannot be dismissed; it completes, state still reconciles, `RequestCancelled(whileInFlight=true)` is emitted and `RequestCompleted` is suppressed.
  * others who joined the same request keep waiting.
* **Errors:** thrown platform errors → `RequestFailed` + `outcome = Failed` with a `PermissionError`; the queue keeps working.
* **Config errors** (missing manifest/plist) fail the request without calling native code. On iOS this matters: a missing usage key would crash the app.
* **Close:** `manager.close()` cancels the worker; queued requests complete with `Cancelled`.

## 8. Concurrency model

* All internal coroutines run on a single-parallelism dispatcher (`Dispatchers.Default.limitedParallelism(1)`); tests inject their own.
* Shared mutable state is guarded: registry writes by the engine `Mutex`, request bookkeeping by the coordinator `Mutex`, flags by `StateFlow`.
* Android UI work (`ActivityResultRegistry`, lifecycle observers) hops to `Dispatchers.Main.immediate`; iOS `CLLocationManager` is created on the main thread.
* Cleanup: lifecycle/receiver/camera observers are `callbackFlow`s whose `awaitClose` unregisters them when the manager scope is cancelled; iOS notification tokens are removed in `close()`.
* `PermissionManager.getInstance()` lazily provides one process-wide manager using the default configuration; `PermissionManager.create(config)` creates independent managers. Do not close the shared instance while it is in use. Android's `Application` reference (needed, set once) and `WeakReference` activity tracker remain shared platform state; each manager has its own registries.

## 9. Device services

Separate from permissions (`DeviceService`: Location, Bluetooth, Nfc, Camera; `ServiceState`: Enabled/Disabled/Unknown/Unsupported).
`manager.monitorServices(...)` reads the initial state, then listens to platform changes (broadcast receivers / delegates) and re-checks on foreground.
Events fire only for known→known changes; `Unknown → known` updates `serviceStates` silently.

| | Android | iOS |
|---|---|---|
| Location | `isLocationEnabled` + provider/mode broadcasts | `locationServicesEnabled` + delegate callback |
| Bluetooth | adapter state broadcast; if reading the adapter requires missing/revoked `BLUETOOTH_CONNECT`, state is `Unknown` | `CBCentralManager` state, only created after authorization is decided (avoids a surprise prompt) |
| NFC | adapter state broadcast | Unsupported |
| Camera | `CameraManager` availability callback (Disabled = all cameras in use) | static check, no change notifications |

## 10. Verification status

Verified in the current Windows/Android environment:

* `:permissions-core:testDebugUnitTest` — passed.
* `:permissions-core:connectedDebugAndroidTest`, filtered to `bluetoothStateIsUnknownWhenConnectPermissionHasBeenRevoked` — passed on Android 16. The test reproduced an escaping `SecurityException` before the fix and now confirms the service state falls back to `Unknown`.
* `:libtest:compileDebugKotlin` — passed after removing disposal-time closure of the shared manager.

The iOS targets were not built (Kotlin/Native Apple-framework builds require macOS and Xcode). Real system permission prompts and Settings transitions still need manual or UI-automation testing.

### Test coverage (commonTest, with `FakeDelegate` / `FakeLifecycle` / `FakeServices`)

initial snapshot · revoked/restored via foreground · no duplicate events · native-callback reconcile · multiple and late subscribers ·
request → state + event + requestId · partial grants · onlyMissing · dependency staging and blocking · duplicate and concurrent requests ·
queued vs in-flight cancellation · unsupported permissions · configuration errors · platform failure recovery · group transitions ·
service events · unregister vs groups · planner expand/stages/cycles.

## 11. Extending

* **New permission:** add an object to `Permission` (+ `Permission.all`), then handle it in `androidSpec(...)` and in the iOS `status/request/configurationError/nativeKey` `when`s. The compiler flags every non-exhaustive `when`.
* **Custom dependency:** `PermissionManagerConfig(dependencies = mapOf(X to listOf(Dependency(Y))))`.
* **New platform (e.g. desktop):** implement the three contracts and an `actual createPlatformComponents`.
