plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
android {
    namespace = "com.sureshot.paper"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.sureshot.paper"
        minSdk = 24
        targetSdk = 35
        versionCode = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()
        versionName = "1.0." + (System.getenv("GITHUB_RUN_NUMBER") ?: "0")
    }
    val ks = rootProject.file("signing/release.jks")
    signingConfigs {
        if (ks.exists()) create("fixed") {
            storeFile = ks
            storePassword = System.getenv("KEYSTORE_PW")
            keyAlias = "sureshot"
            keyPassword = System.getenv("KEYSTORE_PW")
        }
    }
    buildTypes {
        release { isMinifyEnabled = false; if (ks.exists()) signingConfig = signingConfigs.getByName("fixed") }
        debug { if (ks.exists()) signingConfig = signingConfigs.getByName("fixed") }
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
}
dependencies { implementation("androidx.webkit:webkit:1.12.1") }
