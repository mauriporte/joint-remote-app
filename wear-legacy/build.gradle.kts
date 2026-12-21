import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// The watch remote for Android Wear 1.x watches (the Sony SmartWatch 3, Android 6.0): the same screens as wear/, from
// the same sources, without the tile, which needs Wear OS. Same package and signing key as the phone app (Data Layer).
// the JR_LOCAL_PROPERTIES environment variable can point at a local.properties kept outside the checkout (missing file = unsigned build)
val local = Properties().apply { (System.getenv("JR_LOCAL_PROPERTIES")?.let { File(it) } ?: rootProject.file("local.properties")).takeIf { it.exists() }?.inputStream()?.use { load(it) } }

android {
    namespace = "com.mau.remote.wear"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.mau.remote"
        minSdk = 23 // Android Wear 1.5
        targetSdk = 35
        versionCode = 17
        versionName = "0.17-legacy"
    }
    sourceSets["main"].apply {
        java.srcDirs("src/main/java", "../wear/src/shared/java") // wear/'s screens; no tile (NoTiles.kt is the no-op)
        res.srcDirs("../app/src/main/res")
    }
    signingConfigs {
        local.getProperty("release.storeFile")?.let { path ->
            create("release") {
                storeFile = file(path)
                storePassword = local.getProperty("release.storePassword")
                keyAlias = local.getProperty("release.keyAlias")
                keyPassword = local.getProperty("release.keyPassword")
            }
        }
    }
    buildTypes {
        release { signingConfig = signingConfigs.findByName("release") }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    // the 2016 Data Layer API: the SmartWatch 3 has Play services 8.7, the current library wants 20.3+
    implementation("com.google.android.gms:play-services-wearable:8.4.0")
}
