pluginManagement { repositories { google(); mavenCentral(); gradlePluginPortal() } }
dependencyResolutionManagement { repositories { google(); mavenCentral() } }
rootProject.name = "kmp-permissions"
include(":permissions-core", ":permissions-compose")
include(":libtest")
