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
        versionCode = 3
        versionName = "0.2.1-usb-interface-test"
    }
}
