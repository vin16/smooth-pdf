plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.smoothnotes.pdf"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.smoothnotes.pdf"
        // API 29 (Android 10) required for CanvasFrontBufferedRenderer & HardwareBuffer low-latency ink
        minSdk = 29
        targetSdk = 35
        versionCode = 1
        versionName = "1.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)

    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.activity:activity-compose:1.9.3")

    // Jetpack Compose Material 3
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")

    // Ultra-Low-Latency Front-Buffer Rendering (bypasses SurfaceFlinger double/triple buffering)
    implementation("androidx.graphics:graphics-core:1.0.4")

    // Stylus Motion Prediction (renders 1-2 frames ahead of the pen tip)
    implementation("androidx.input:input-motionprediction:1.0.1")

    // Coroutines for off-main-thread PDF rendering and export
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
}
