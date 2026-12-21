import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// machine-specific settings, never committed: the release signing key (the same one as Joint Launcher, see README)
// the JR_LOCAL_PROPERTIES environment variable can point at a local.properties kept outside the checkout (missing file = unsigned build)
val local = Properties().apply { (System.getenv("JR_LOCAL_PROPERTIES")?.let { File(it) } ?: rootProject.file("local.properties")).takeIf { it.exists() }?.inputStream()?.use { load(it) } }

android {
    namespace = "com.mau.remote"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.mau.remote" // one APK for the phone, the tablet and the TV
        minSdk = 26
        targetSdk = 35
        versionCode = 64
        versionName = "0.64"
        // peers paired through a relay that nothing can control (the iPhone web app), left out of every device list; comma-separated, kept out of git
        buildConfigField("String", "HIDDEN_HOSTS", "\"${local.getProperty("hidden.hosts").orEmpty()}\"")
    }
    buildFeatures { buildConfig = true }
    signingConfigs {
        // release.storeFile / storePassword / keyAlias / keyPassword in local.properties; without them, release builds stay unsigned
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
    implementation("com.google.android.gms:play-services-wearable:18.2.0") // the watch's link to this phone
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303") // real org.json; Android's is stubbed in unit tests
}
