package dev.permissionkit

/** Device-level services. Distinct from permissions: location permission granted does not mean GPS is on. */
enum class DeviceService {
    /** Device location providers or location services. */
    Location,
    /** Bluetooth radio state. */
    Bluetooth,
    /** Near-field communication radio state. */
    Nfc,
    /** Whether a device camera is currently available. */
    Camera,
}

/** Current availability of a monitored [DeviceService]. */
enum class ServiceState {
    /** The service is available. */
    Enabled,
    /** The service is unavailable. */
    Disabled,
    /** Cannot be determined right now (e.g. iOS Bluetooth before authorization, to avoid triggering a prompt). */
    Unknown,
    /** This service cannot be monitored on the current platform. */
    Unsupported;

    /** Whether the state is known as either [Enabled] or [Disabled]. */
    val isKnown: Boolean get() = this == Enabled || this == Disabled
}
