plugins {
    id("com.android.application")
}

android {
    namespace = "com.anas.incomingtest"
    compileSdk = 37
    defaultConfig {
        applicationId = "com.anas.incomingtest"
        minSdk = 30
        targetSdk = 37
        versionCode = 1
        versionName = "1.0"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
