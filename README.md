# kmp-permissions

Event-driven permission management for Kotlin Multiplatform and Compose Multiplatform. `permissions-core` contains shared models and
request orchestration; select only the permission-family artifacts your app needs. The library **never shows app UI or navigates on your
behalf**; your app decides how to explain a request, respond to a denial, or send a user to Settings.

## Modules

| Module | Contents |
|---|---|
| `permissions-core` | Common models, provider SPI, request planning, coordination, and lifecycle orchestration |
| `permissions-location`, `permissions-camera`, `permissions-microphone`, `permissions-notifications` | Location, capture, and notification handling |
| `permissions-photos`, `permissions-videos`, `permissions-audio-media` | Image, video, and audio-media handling |
| `permissions-contacts`, `permissions-calendar`, `permissions-speech`, `permissions-motion`, `permissions-bluetooth` | Contacts, calendar, speech, motion, and Bluetooth handling |
| `permissions-system-alert-window`, `permissions-exact-alarms`, `permissions-all-files` | Android special-access settings flows |
| `permissions-compose` | Optional Compose state and event collection helpers; core has no Compose dependency |

Each family artifact depends on core and owns its platform permission handling. Android manifest declarations merge from the family
artifacts selected by the app. iOS usage-description strings must be added by the host app to `Info.plist`; library artifacts cannot
insert those keys into an app's property list. See the [platform guide](docs/PLATFORMS.md) for the family-to-key mapping.

## Quick example

```kotlin
val manager = PermissionManager.create(
    providers = listOf(LocationPermissionProvider()),
)

scope.launch {
    manager.register(setOf(Permission.FineLocation)).join()
    manager.observe(Permission.FineLocation).collect { state ->
        // Update app UI or logic from the latest known state.
    }
}

scope.launch {
    val result = manager.request(Permission.FineLocation)
    if (result.isGranted) startLocationFeature()
}
```

Add only the matching dependency and provider, for example `permissions-camera` with `CameraPermissionProvider()`. A permission family
without a selected provider resolves as `Unsupported`. `request()` also registers a permission if needed. Use `manager.states` as the
current source of truth; `manager.events` is a non-replaying stream for reacting to transitions. The API does not display a custom
rationale UI.

## Documentation

* [Usage guide](docs/USAGE.md) – opt-in dependencies, manager ownership, registration, observation, requests, groups, events, services, Settings, and Compose
* [Platform guide](docs/PLATFORMS.md) – family-specific Android manifest merging and iOS Info.plist keys
* [Architecture](docs/ARCHITECTURE.md) – state reconciliation, event delivery, concurrency, request coordination, and testing
