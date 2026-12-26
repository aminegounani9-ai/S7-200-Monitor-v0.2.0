import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.s7monitor.usb"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.s7monitor.usb"
        minSdk = 26
        targetSdk = 35
        versionCode = 16
        versionName = "0.4.0-alpha10"
    }

    signingConfigs {
        // A fixed debug key, so each build installs over the last one and keeps the history.
        // It is public on purpose: a store release needs a private key kept outside the repository.
        getByName("debug") {
            storeFile = file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

dependencies {
    implementation(project(":plc-core"))
    testImplementation(testFixtures(project(":plc-core")))
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1")
}
