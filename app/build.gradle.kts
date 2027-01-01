plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.dailymix.workout"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.dailymix.workout"
        minSdk = 26
        targetSdk = 35
        versionCode = 5
        versionName = "1.4.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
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
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-ktx:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.9.0")
    // Official stable Android Health Connect SDK (two-way Samsung Health sync)
    implementation("androidx.health.connect:connect-client:1.1.0")
    // Official Wearable Data Layer SDK (bidirectional Phone <-> Galaxy Watch 9 sync)
    implementation("com.google.android.gms:play-services-wearable:20.0.1")
}
