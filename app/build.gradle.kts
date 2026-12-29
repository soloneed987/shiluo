plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }
android {
    namespace = "com.lostrealm.assistant"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.lostrealm.assistant"
        minSdk = 30; targetSdk = 35; versionCode = 1; versionName = "0.1"
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
}
