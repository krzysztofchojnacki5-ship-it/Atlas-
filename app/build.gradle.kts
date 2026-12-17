plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
android {
    namespace = "pl.atlas.app"
    compileSdk = 36
    defaultConfig {
        applicationId = "pl.atlas.app"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildTypes {
        release { isMinifyEnabled = false }
    }
}
dependencies {
    implementation("androidx.core:core-ktx:1.17.0")
    // Google ML Kit on-device translation; downloaded language models run locally.
    implementation("com.google.mlkit:translate:17.0.3")
    // Bundled Latin text-recognition model for offline OCR (Polish/English).
    implementation("com.google.mlkit:text-recognition:16.0.1")
}
