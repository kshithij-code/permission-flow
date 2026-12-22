# Architecture

## 1. The idea in one paragraph

`permissions-core` retains public permission models, request planning/coordination, state reconciliation, and lifecycle handling.
Native permission operations live in opt-in family artifacts. The app supplies only the selected providers through the core-owned
`PermissionProvider` SPI; the composed manager routes each permission and service to its provider. Everything else (events, groups,
queueing, dependency staging) remains shared, and every state change funnels through one reconciliation engine.

## 2. Component map

```
 App ── selected family providers ──► PermissionProvider SPI in permissions-core
  │                                      │
  └── PermissionManager.create(...) ────┘
                                         │
                                         ▼
                              Shared engine and registries
          AppLifecycleObserver ─────► Foreground / Background
          Provider service flows ───► state() / changes()
          Native status / request results
          │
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
 PermissionRequestCoordinator ── FIFO queue → RequestPlanner (dependency stages) → selected provider requests
             ▲
 DefaultPermissionManager  ← the public PermissionManager API
```

| Component | Contract / implementation | File |
|---|---|---|
| Provider SPI | `PermissionProvider` | `PermissionProvider.kt` |
| Selected provider composition | `SelectedPermissionDelegate`, `SelectedDeviceServiceMonitor` | `internal/ProviderComposition.kt` |
| Platform settings fallback | `SettingsOpener` | Platform `*SettingsDelegate` actuals |
| Platform lifecycle | `AppLifecycleObserver` | `internal/PlatformContracts.kt` and platform actuals |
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
3. **Native callbacks** where provided (for example location and Bluetooth provider callbacks) → `reconcileOnly(...)`.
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
  Defaults come from the selected providers (location: Background→Fine|Coarse on Android API 29+ and iOS) and can be extended via `PermissionManagerConfig.dependencies`.
  Cycles are rejected at `create()`.
* **Batching:** each selected provider partitions its permissions into compatible native requests. Android runtime permissions may share
  one dialog; Settings-based special access is requested one at a time. iOS providers batch only permissions sharing the same native
  authorization (for example the three Bluetooth permissions within `permissions-bluetooth`).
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
* Android UI work (`ActivityResultRegistry`, lifecycle observers) hops to `Dispatchers.Main.immediate`; providers create UI-bound native objects on their required threads.
* Cleanup: lifecycle/receiver/camera observers are `callbackFlow`s whose `awaitClose` unregisters them when the manager scope is cancelled; iOS notification tokens are removed in `close()`.
* `PermissionManager.create(providers, config)` creates an independently owned manager with only those providers. There is no implicit all-family singleton or compatibility bundle. Android's `Application` reference and activity tracker are shared platform bootstrap state; each manager owns its providers, registries, and service subscriptions.

## 9. Device services

Separate from permissions (`DeviceService`: Location, Bluetooth, Nfc, Camera; `ServiceState`: Enabled/Disabled/Unknown/Unsupported).
`manager.monitorServices(...)` reads the initial state, then listens to platform changes (broadcast receivers / delegates) and re-checks on foreground.
Events fire only for known→known changes; `Unknown → known` updates `serviceStates` silently.

| | Android | iOS |
|---|---|---|
| Location (`permissions-location`) | `isLocationEnabled` + provider/mode broadcasts | `locationServicesEnabled` + location delegate callback |
| Bluetooth (`permissions-bluetooth`) | adapter state broadcast; if reading the adapter requires missing/revoked `BLUETOOTH_CONNECT`, state is `Unknown` | `CBCentralManager` state, only created after authorization is decided (avoids a surprise prompt) |
| NFC | adapter state broadcast | Unsupported |
| Camera (`permissions-camera`) | `CameraManager` availability callback (Disabled = all cameras in use) | static check and device connection notifications |

## 10. Validation strategy

* Compile `permissions-core`, every selected family artifact, `permissions-compose`, and the Android/CMP sample consumers for their supported targets.
* Run core composition and orchestration tests, then provider mapping/configuration tests for each family.
* Verify iOS usage-description keys in the host app and exercise native permission prompts and Settings transitions on devices or simulators.

### Existing core test coverage (`commonTest`, with fakes)

initial snapshot · selected/absent providers · duplicate provider coverage · revoked/restored via foreground · no duplicate events · native-callback reconcile · multiple and late subscribers ·
request → state + event + requestId · partial grants · onlyMissing · dependency staging and blocking · duplicate and concurrent requests ·
queued vs in-flight cancellation · unsupported permissions · configuration errors · platform failure recovery · group transitions ·
service events · unregister vs groups · planner expand/stages/cycles.

## 11. Extending

* **New permission family:** add any required shared `Permission` model, publish a separate artifact that implements `PermissionProvider`, and contribute only that family's native calls, config validation, manifest declarations, service capabilities, and tests. Do not add a default handler to core.
* **Custom dependency:** `PermissionManagerConfig(dependencies = mapOf(X to listOf(Dependency(Y))))`.
* **New platform (e.g. desktop):** implement settings, lifecycle, service platform components, and actual providers for supported families.
