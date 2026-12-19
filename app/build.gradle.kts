plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }
android {
    namespace = "com.ricks.nevslive"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.ricks.nevslive"
        minSdk = 26; targetSdk = 35
        versionCode = 10002; versionName = "1.0.2"
    }
    signingConfigs {
        create("release") {
            val ks = System.getenv("NEVS_LIVE_KEYSTORE_PATH")
            if (!ks.isNullOrBlank()) {
                storeFile = file(ks)
                storePassword = System.getenv("NEVS_LIVE_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("NEVS_LIVE_KEY_ALIAS")
                keyPassword = System.getenv("NEVS_LIVE_KEY_PASSWORD")
            }
        }
    }
    buildTypes { release { isMinifyEnabled = false
        signingConfig = if (!System.getenv("NEVS_LIVE_KEYSTORE_PATH").isNullOrBlank()) signingConfigs.getByName("release") else signingConfigs.getByName("debug")
        proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro") } }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
}
dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-ktx:1.9.2")
    val cameraxVersion = "1.3.4"
    implementation("androidx.camera:camera-core:$cameraxVersion")
    implementation("androidx.camera:camera-camera2:$cameraxVersion")
    implementation("androidx.camera:camera-lifecycle:$cameraxVersion")
    implementation("androidx.camera:camera-view:$cameraxVersion")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
}
