import org.gradle.api.publish.PublishingExtension
import org.gradle.api.publish.maven.MavenPublication

plugins {
    alias(libs.plugins.kotlinMultiplatform) apply false
    alias(libs.plugins.androidLibrary) apply false
    alias(libs.plugins.composeMultiplatform) apply false
    alias(libs.plugins.composeCompiler) apply false
    alias(libs.plugins.androidApplication) apply false
    alias(libs.plugins.kotlinAndroid) apply false

    alias(libs.plugins.maven.publish) apply false
    kotlin("jvm")
}

allprojects {
    group = "io.github.kshithij-code"
    version = "0.1.1"
}

subprojects {
    val publishingProject = this
    plugins.withId("com.vanniktech.maven.publish") {
        if (publishingProject.name.startsWith("permissions-") &&
            publishingProject.name !in setOf("permissions-core", "permissions-compose")
        ) {
            val familyName = publishingProject.name.removePrefix("permissions-")
                .split('-')
                .joinToString(" ") { it.replaceFirstChar(Char::uppercase) }
            publishingProject.extensions.configure<PublishingExtension> {
                publications.withType<MavenPublication>().configureEach {
                    pom {
                        name = "Permission Flow $familyName"
                        description =
                            "Kotlin Multiplatform provider for the ${familyName.lowercase()} permission family."
                        url = "https://github.com/kshithij-code/permission-flow"
                        licenses {
                            license {
                                name = "The Apache License, Version 2.0"
                                url = "https://www.apache.org/licenses/LICENSE-2.0.txt"
                                distribution = "https://www.apache.org/licenses/LICENSE-2.0.txt"
                            }
                        }
                        developers {
                            developer {
                                id = "kshithij-code"
                                url = "https://github.com/kshithij-code"
                            }
                        }
                        scm {
                            url = "https://github.com/kshithij-code/permission-flow"
                            connection =
                                "scm:git:git://github.com/kshithij-code/permission-flow.git"
                            developerConnection =
                                "scm:git:ssh://git@github.com/kshithij-code/permission-flow.git"
                        }
                    }
                }
            }
        }
    }
}
repositories {
    mavenCentral()
}
dependencies {
    testImplementation(kotlin("test"))
}
kotlin {
    jvmToolchain(17)
}