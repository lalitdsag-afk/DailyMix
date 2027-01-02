plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.dailymix.watch"
    compileSdk = 36

    defaultConfig {
        // MUST match phone app's applicationId so Wearable Data Layer can communicate!
        applicationId = "com.dailymix.workout"
        minSdk = 30
        targetSdk = 35
        versionCode = 1007
        versionName = "1.6.0-wear"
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
    implementation("androidx.concurrent:concurrent-futures-ktx:1.2.0")
    implementation("com.google.guava:guava:33.3.1-android")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.9.0")
    // Official Wear OS Health Services SDK for real watch heart rate & calorie sensors
    implementation("androidx.health:health-services-client:1.1.0")
    // Official Wearable Data Layer SDK (bidirectional Watch <-> Phone sync)
    implementation("com.google.android.gms:play-services-wearable:20.0.1")
}
