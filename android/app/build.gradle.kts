import java.util.Properties

plugins {
    alias(libs.plugins.androidApplication)
    alias(libs.plugins.composeCompiler)
}

// Versi app: android/version.properties (bisa ditimpa dengan -PappVersionName=x.y.z untuk tes).
val appVersionName: String = (findProperty("appVersionName") as String?)
    ?: Properties().apply { rootProject.file("version.properties").inputStream().use { load(it) } }
        .getProperty("versionName")
val appVersionCode: Int = appVersionName.split(".").map { it.toInt() }
    .let { (major, minor, patch) -> major * 10000 + minor * 100 + patch }

// Kunci rilis ada di luar repo: ~/.config/videodownloader/keystore.properties
// (storeFile, storePassword, keyAlias, keyPassword) atau path dari env VD_KEYSTORE_PROPERTIES.
// Semua rilis WAJIB pakai kunci yang sama, kalau tidak update tidak bisa "replace".
val releaseKeystore = Properties().apply {
    val path = System.getenv("VD_KEYSTORE_PROPERTIES")
        ?: "${System.getProperty("user.home")}/.config/videodownloader/keystore.properties"
    file(path).takeIf { it.exists() }?.inputStream()?.use { load(it) }
}

android {
    namespace = "com.videodownloader.app"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.videodownloader.app"
        minSdk = 26
        targetSdk = 36
        versionCode = appVersionCode
        versionName = appVersionName
        // Repo GitHub tempat app mengecek update (Releases).
        buildConfigField("String", "UPDATE_REPO", "\"epamemo/video-downloader\"")
    }

    signingConfigs {
        if (releaseKeystore.isNotEmpty()) {
            create("release") {
                storeFile = file(releaseKeystore.getProperty("storeFile"))
                storePassword = releaseKeystore.getProperty("storePassword")
                keyAlias = releaseKeystore.getProperty("keyAlias")
                keyPassword = releaseKeystore.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release")
        }
    }

    // Satu APK per arsitektur CPU (yt-dlp membawa Python + ffmpeg native, jadi lumayan besar),
    // plus satu APK "universal" yang jalan di semua HP.
    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "armeabi-v7a", "x86_64")
            isUniversalApk = true
        }
    }

    packaging {
        // Library youtubedl-android menjalankan binary dari nativeLibraryDir, jadi .so harus diekstrak.
        jniLibs.useLegacyPackaging = true
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.work.runtime)
    implementation(libs.youtubedl.library)
    implementation(libs.youtubedl.ffmpeg)
}
