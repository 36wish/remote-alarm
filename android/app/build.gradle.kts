plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Set by the GitHub workflow so every release has a higher version than the last.
val buildNumber = System.getenv("BUILD_NUMBER")?.toIntOrNull() ?: 0

android {
    namespace = "com.remotealarm"
    // Compile against a current SDK (needed by the AndroidX libraries), but target Android 10.
    compileSdk = 34

    defaultConfig {
        applicationId = "com.remotealarm"
        minSdk = 26
        targetSdk = 29
        versionCode = maxOf(1, buildNumber)
        versionName = "1.0.$buildNumber"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // Signed with the debug key so `assembleRelease` gives an installable APK for sideloading.
            // Swap in your own signingConfig before publishing anywhere.
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }

    lint {
        // Target 29 is intentional (Android 10). Play Store would want a newer target; sideloading doesn't.
        disable += "ExpiredTargetSdkVersion"
        abortOnError = false
        checkReleaseBuilds = false
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.work:work-runtime-ktx:2.9.1")
}
