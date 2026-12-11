plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.mbaku.app"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.mbaku.app"
        minSdk = 26
        targetSdk = 34
        versionCode = 14
        versionName = "3.3"
        buildConfigField("int", "NUMERO", System.getenv("GITHUB_RUN_NUMBER") ?: "0")
        // Cerveau MBAKU (Railway). Aucun secret dans l'appli : le téléphone crée sa propre clé au premier lancement.
        buildConfigField("String", "CERVEAU", "\"https://mbaku-production.up.railway.app\"")
        // Zaraki (courses et foot), surveillé par la sentinelle ; Mbaku lui parle via son propre cerveau.
        buildConfigField("String", "ZARAKI_URL", "\"https://zaraki-production-8f6674db.up.railway.app\"")
    }

    buildFeatures { buildConfig = true }

    // Sur GitHub, la clé Mbaku (cache privé) signe toujours l'APK : les mises à jour s'installent par-dessus.
    val cle = System.getenv("MBAKU_KEYSTORE")?.let { file(it) }?.takeIf { it.exists() }
    if (cle != null) {
        signingConfigs {
            create("mbaku") {
                storeFile = cle
                storePassword = "android"
                keyAlias = "mbaku"
                keyPassword = "android"
            }
        }
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
            if (cle != null) signingConfig = signingConfigs.getByName("mbaku")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    // Vosk : reconnaissance du mot d'éveil « Mbaku » sur le téléphone, sans internet ni clé.
    implementation("com.alphacephei:vosk-android:0.3.47@aar")
    implementation("net.java.dev.jna:jna:5.13.0@aar")
}
