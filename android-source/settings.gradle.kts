pluginManagement { repositories { google(); mavenCentral(); gradlePluginPortal() } }
dependencyResolutionManagement { repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS); repositories { google(); mavenCentral() } }
rootProject.name = "S7-200-Monitor"
// plc-core is plain Kotlin/JVM: protocol, history rules and exports are tested without a phone.
include(":plc-core")
include(":app")
