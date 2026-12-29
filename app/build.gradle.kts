plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }
android {
    namespace = "com.lostrealm.assistant"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.lostrealm.assistant"
        minSdk = 24; targetSdk = 34; versionCode = 4; versionName = "0.4"
    }
    signingConfigs { getByName("debug") { storeFile = file("debug.keystore") } }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
}
