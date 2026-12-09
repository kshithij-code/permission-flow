import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlinMultiplatform)
    alias(libs.plugins.androidLibrary)
    alias(libs.plugins.composeMultiplatform)
    alias(libs.plugins.composeCompiler)

    alias(libs.plugins.maven.publish)
}

kotlin {
    androidTarget { compilerOptions { jvmTarget.set(JvmTarget.JVM_17) } }
    iosX64(); iosArm64(); iosSimulatorArm64()
    sourceSets {
        commonMain.dependencies {
            api(project(":permissions-core"))
            implementation(compose.runtime)
        }
    }
}

android {
    namespace = "dev.permissionflow.compose"
    compileSdk = 35
    defaultConfig { minSdk = 24 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
mavenPublishing {
    publishToMavenCentral()
    signAllPublications()
    
    coordinates(
        groupId = "io.github.kshithij-code",
        artifactId = "permissions-compose",
        version = "0.1.0"
    )

    pom {
        name = "Permission Flow Compose"
        description = "Compose Multiplatform integration for Permission Flow."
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
            connection = "scm:git:git://github.com/kshithij-code/permission-flow.git"
            developerConnection = "scm:git:ssh://git@github.com/kshithij-code/permission-flow.git"
        }
    }
}