plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "dev.omnihub.thor"
    compileSdk = 34

    defaultConfig {
        applicationId = "dev.omnihub.thor"
        minSdk = 30
        targetSdk = 34
        versionCode = 1
        versionName = "1.0.0"
    }

    // A release is signed with your own key when these are set; otherwise
    // with the local debug key.
    val store = System.getenv("THOR_KEYSTORE")
    signingConfigs {
        if (store != null) {
            create("own") {
                storeFile = file(store)
                storePassword = System.getenv("THOR_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("THOR_KEY_ALIAS")
                keyPassword = System.getenv("THOR_KEYSTORE_PASSWORD")
            }
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName(if (store != null) "own" else "debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    testOptions {
        unitTests.isIncludeAndroidResources = true
        unitTests.all {
            it.systemProperty("robolectric.dependency.repo.url", "https://maven-central.storage-download.googleapis.com/maven2")
            it.systemProperty("robolectric.dependency.repo.id", "google-mirror")
        }
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("androidx.test:core:1.6.1")
}
