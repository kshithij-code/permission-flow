# kmp-permissions

Event-driven permission management for Kotlin Multiplatform and Compose Multiplatform. Register permissions to track them,
request access when needed, and observe current state and transitions. The library **never shows app UI or navigates on your behalf**;
your app decides how to explain a request, respond to a denial, or send a user to Settings.

## Modules

| Module | Contents |
|---|---|
| `permissions-core` | Common permission, request, event, group, and device-service APIs with Android and iOS implementations |
| `permissions-compose` | Optional Compose state and event collection helpers; core has no Compose dependency |

## Quick example

```kotlin
val manager = PermissionManager.getInstance()

scope.launch {
    manager.register(setOf(Permission.Camera)).join()
    manager.observe(Permission.Camera).collect { state ->
        // Update app UI or logic from the latest known state.
    }
}

scope.launch {
    val result = manager.request(Permission.Camera)
    if (result.isGranted) startCameraFeature()
}
```

`request()` also registers a permission if needed. Use `manager.states` as the current source of truth; `manager.events` is a
non-replaying stream for reacting to transitions. The API does not display a custom rationale UI.

## Documentation

* [Usage guide](docs/USAGE.md) – setup, manager ownership, registration, observation, requests, groups, events, services, Settings, and Compose
* [Platform guide](docs/PLATFORMS.md) – Android manifest and iOS Info.plist setup, platform mappings, and limitations
* [Architecture](docs/ARCHITECTURE.md) – state reconciliation, event delivery, concurrency, request coordination, and testing
