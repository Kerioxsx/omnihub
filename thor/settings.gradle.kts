pluginManagement {
    repositories {
        google()
        // Google's copy of Maven Central, which rate-limits less.
        maven { url = uri("https://maven-central.storage-download.googleapis.com/maven2/") }
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositories {
        google()
        // Google's copy of Maven Central, which rate-limits less.
        maven { url = uri("https://maven-central.storage-download.googleapis.com/maven2/") }
        mavenCentral()
    }
}
rootProject.name = "OmniStorage"
include(":app")
