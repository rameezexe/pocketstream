import java.io.FileInputStream
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Release signing config is loaded from ../keystore.properties if present (kept out
// of source control). Without it, release builds fall back to the debug key so the
// project still builds for anyone who clones it.
val keystorePropsFile = rootProject.file("keystore.properties")
val keystoreProps = Properties().apply {
    if (keystorePropsFile.exists()) load(FileInputStream(keystorePropsFile))
}

android {
    namespace = "com.pocketstream.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.pocketstream.app"
        minSdk = 24
        targetSdk = 35
        versionCode = 4
        versionName = "0.4"
    }

    signingConfigs {
        if (keystorePropsFile.exists()) {
            create("release") {
                storeFile = rootProject.file(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = if (keystorePropsFile.exists())
                signingConfigs.getByName("release") else signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }

    buildFeatures { compose = true }

    // ffmpeg/ffprobe ship as lib*.so in jniLibs; legacy packaging forces the
    // installer to extract them into an executable nativeLibraryDir so we can
    // exec them (the way the Node prototype spawns ffmpeg).
    packaging {
        jniLibs {
            useLegacyPackaging = true
            // ffmpeg/ffprobe are executables shipped as lib*.so — don't strip them.
            keepDebugSymbols.add("**/libffmpeg.so")
            keepDebugSymbols.add("**/libffprobe.so")
        }
        resources { excludes += "/META-INF/{AL2.0,LGPL2.1}" }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")

    // Jetpack Compose (Material 3) — the native UI.
    implementation(platform("androidx.compose:compose-bom:2024.09.00"))
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")

    // QR code of the access link (phone-to-phone pairing without typing a URL).
    implementation("com.google.zxing:core:3.5.3")

    // Embedded HTTP server (single small jar, no transitive baggage)
    implementation("org.nanohttpd:nanohttpd:2.3.1")

    // mkv/avi inline streaming uses bundled ffmpeg/ffprobe CLI binaries shipped as
    // lib*.so under app/src/main/jniLibs/<abi>/ (exec'd like the Node prototype's
    // spawn). If the binaries are absent the app still runs; mkv/avi become
    // download-only, exactly like the Node version without ffmpeg.
}
