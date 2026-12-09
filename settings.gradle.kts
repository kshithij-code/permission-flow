pluginManagement { repositories { google(); mavenCentral(); gradlePluginPortal() } }
dependencyResolutionManagement { repositories { google(); mavenCentral() } }
rootProject.name = "permission-flow"
include(":permissions-core", ":permissions-compose")
include(":libtest")
