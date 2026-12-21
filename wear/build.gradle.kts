import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// same signing key as the phone app: the Wear Data Layer only connects apps with the same package and signature
// the JR_LOCAL_PROPERTIES environment variable can point at a local.properties kept outside the checkout (missing file = unsigned build)
val local = Properties().apply { (System.getenv("JR_LOCAL_PROPERTIES")?.let { File(it) } ?: rootProject.file("local.properties")).takeIf { it.exists() }?.inputStream()?.use { load(it) } }

android {
    namespace = "com.mau.remote.wear"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.mau.remote" // must match the phone app
        minSdk = 30 // Wear OS 3 (the Fossil Gen 6)
        targetSdk = 35
        versionCode = 17
        versionName = "0.17"
    }
    // the phone app's icons (line icons, the app icon), so both look the same without copies
    sourceSets["main"].res.srcDirs("src/main/res", "../app/src/main/res")
    // the screens and the phone link, shared with wear-legacy (Android Wear 1.x); the tile stays in src/main
    sourceSets["main"].java.srcDirs("src/main/java", "src/shared/java")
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
    implementation("com.google.android.gms:play-services-wearable:18.2.0") // messages to the phone
    implementation("androidx.wear.tiles:tiles:1.4.1") // the remote tile
    implementation("androidx.wear.protolayout:protolayout:1.2.1")
    implementation("androidx.concurrent:concurrent-futures:1.2.0") // tiles answer with futures
}
