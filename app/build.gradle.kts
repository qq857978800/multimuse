plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.multimuse.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.multimuse.app"
        minSdk = 26
        targetSdk = 35
        versionCode = 4
        versionName = "1.0.3"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
        debug {
            // Debug signing: fine for sideloading on 尹老板's own phone.
            // Overwrite-installing a newer APK signed with the same key
            // keeps app data and WebView login profiles.
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation("androidx.webkit:webkit:1.12.1")
}
