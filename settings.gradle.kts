pluginManagement { repositories { google(); mavenCentral(); gradlePluginPortal() }
    plugins {
        kotlin("jvm") version "2.5.0"
    }
}
plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "0.10.0"
}
dependencyResolutionManagement { repositories { google(); mavenCentral() } }
rootProject.name = "permission-flow"
include(
    ":permissions-core",
    ":permissions-compose",
    ":permissions-location",
    ":permissions-camera",
    ":permissions-microphone",
    ":permissions-notifications",
    ":permissions-photos",
    ":permissions-videos",
    ":permissions-audio-media",
    ":permissions-contacts",
    ":permissions-calendar",
    ":permissions-speech",
    ":permissions-motion",
    ":permissions-bluetooth",
    ":permissions-system-alert-window",
    ":permissions-exact-alarms",
    ":permissions-all-files",
)
include(":libtest")
