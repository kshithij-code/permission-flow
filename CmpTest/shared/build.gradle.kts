import org.gradle.api.publish.maven.internal.publisher.MavenLocalPublisher
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlinMultiplatform)
    alias(libs.plugins.androidLibrary)
    alias(libs.plugins.composeMultiplatform)
    alias(libs.plugins.composeCompiler)
}

repositories {
    google()
    mavenLocal()
    mavenCentral()
}

kotlin {
    listOf(
        iosArm64(),
        iosSimulatorArm64()
    ).forEach { iosTarget ->
        iosTarget.binaries.framework {
            baseName = "Shared"
            isStatic = true
        }
    }
    androidTarget {
        compilerOptions { jvmTarget = JvmTarget.JVM_11 }
    }
    sourceSets {
        androidMain.dependencies {
            implementation(libs.compose.uiToolingPreview)
            implementation(libs.compose.uiTooling)
        }
        commonMain.dependencies {
            implementation(libs.compose.runtime)
            implementation(libs.compose.foundation)
            implementation(libs.compose.material3)
            implementation(libs.compose.ui)
            implementation(libs.compose.components.resources)
            implementation(libs.compose.uiToolingPreview)
            implementation(libs.androidx.lifecycle.viewmodelCompose)
            implementation(libs.androidx.lifecycle.runtimeCompose)
            implementation("io.github.kshithij-code:permissions-core:0.1.1")
            implementation("io.github.kshithij-code:permissions-compose:0.1.1")
            implementation("io.github.kshithij-code:permissions-location:0.1.1")
            implementation("io.github.kshithij-code:permissions-camera:0.1.1")
            implementation("io.github.kshithij-code:permissions-microphone:0.1.1")
            implementation("io.github.kshithij-code:permissions-notifications:0.1.1")
            implementation("io.github.kshithij-code:permissions-photos:0.1.1")
            implementation("io.github.kshithij-code:permissions-videos:0.1.1")
            implementation("io.github.kshithij-code:permissions-audio-media:0.1.1")
            implementation("io.github.kshithij-code:permissions-contacts:0.1.1")
            implementation("io.github.kshithij-code:permissions-calendar:0.1.1")
            implementation("io.github.kshithij-code:permissions-speech:0.1.1")
            implementation("io.github.kshithij-code:permissions-motion:0.1.1")
            implementation("io.github.kshithij-code:permissions-bluetooth:0.1.1")
            implementation("io.github.kshithij-code:permissions-system-alert-window:0.1.1")
            implementation("io.github.kshithij-code:permissions-exact-alarms:0.1.1")
            implementation("io.github.kshithij-code:permissions-all-files:0.1.1")
        }
        commonTest.dependencies {
            implementation(libs.kotlin.test)
        }
    }
}

android {
    namespace = "com.example.cmptest.shared"
    compileSdk {
        version = release(libs.versions.android.compileSdk.get().toInt()) {
            minorApiLevel = libs.versions.android.compileSdkMinor.get().toInt()
        }
    }
    defaultConfig { minSdk = libs.versions.android.minSdk.get().toInt() }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

