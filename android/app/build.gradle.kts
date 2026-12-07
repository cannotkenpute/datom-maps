plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }

android {
    namespace = "world.datom.maps"
    compileSdk = 35
    defaultConfig {
        applicationId = "world.datom.maps"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "1.0"
        ndk { abiFilters += "arm64-v8a" }
        externalNativeBuild { cmake { cppFlags += "-std=c11" } }
    }
    sourceSets["main"].assets.srcDir("../../ios/resources")
    externalNativeBuild { cmake { path = file("src/main/cpp/CMakeLists.txt"); version = "3.22.1" } }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("org.osmdroid:osmdroid-android:6.1.20")
}
