import java.util.Properties

plugins {
    id("com.android.application")
}

// Kept out of git: local.properties holds gemini.key=...
val localProps = Properties().apply {
    rootProject.file("local.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) }
}

android {
    namespace = "com.anas.pulsedialer"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.anas.pulsedialer"
        minSdk = 30
        targetSdk = 37
        versionCode = 8
        versionName = "1.7"
        buildConfigField("String", "GEMINI_KEY", "\"${localProps.getProperty("gemini.key", "")}\"")

        ndk {
            abiFilters += "arm64-v8a"
        }
        externalNativeBuild {
            cmake {
                cppFlags += "-std=c++17"
                arguments += "-DANDROID_STL=c++_static"
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    buildFeatures {
        buildConfig = true
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    // The AI prompt is private and not in git; see AgentPrompt.
    sourceSets["main"].assets.srcDir(rootProject.file("private/assets"))

    // Only what runs an already prepared voice on this phone's AI chip.
    packaging {
        jniLibs {
            excludes += listOf(
                "**/libQnnHtpPrepare.so", "**/libQnnGpu.so", "**/libQnnDsp*", "**/libQnnHtpV68*",
                "**/libQnnHtpV69*", "**/libQnnHtpV75*", "**/libQnnHtpV79*", "**/libQnnHtpV81*",
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("com.microsoft.onnxruntime:onnxruntime-android-qnn:1.29.0")
    implementation("com.qualcomm.qti:qnn-runtime:2.42.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
}
