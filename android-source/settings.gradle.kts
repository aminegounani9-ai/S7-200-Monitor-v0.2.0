// Google's mirror of Maven Central comes first: Maven Central itself rate-limits builds (HTTP 429).
pluginManagement {
    repositories {
        google()
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        mavenCentral()
    }
}
rootProject.name = "S7-200-Monitor"
// plc-core is plain Kotlin/JVM: protocol, history rules and exports are tested without a phone.
include(":plc-core")
include(":app")
