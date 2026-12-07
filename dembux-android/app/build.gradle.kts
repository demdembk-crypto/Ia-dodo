plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.dembux.app"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.dembux.app"
        minSdk = 26
        targetSdk = 34
        versionCode = 25
        versionName = "3.5.0"
        // Numéro de compilation GitHub (= numéro de la version publiée « dembux-vNN ») : sert à la mise à jour automatique.
        buildConfigField("int", "NUMERO", System.getenv("GITHUB_RUN_NUMBER") ?: "0")
        buildConfigField("String", "SERVEUR", "\"https://quinte-flux-production.up.railway.app\"")
        // Cerveau ZARAKI (Railway) pour Griot : il accepte le jeton de connexion Dembux, aucun secret dans l'appli.
        buildConfigField("String", "ZARAKI_URL", "\"https://zaraki-production-8f6674db.up.railway.app\"")
    }

    buildFeatures { buildConfig = true }

    // Sur GitHub, la clé Dembux (gardée dans le cache privé) signe toujours l'APK :
    // chaque nouvelle version s'installe par-dessus l'ancienne. En local, clé debug habituelle.
    val cle = System.getenv("DEMBUX_KEYSTORE")?.let { file(it) }?.takeIf { it.exists() }
    if (cle != null) {
        signingConfigs {
            create("dembux") {
                storeFile = cle
                storePassword = "android"
                keyAlias = "dembux"
                keyPassword = "android"
            }
        }
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
            if (cle != null) signingConfig = signingConfigs.getByName("dembux")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    // Vosk : reconnaissance du mot magique « Griot » sur le téléphone, sans internet ni clé.
    implementation("com.alphacephei:vosk-android:0.3.47@aar")
    implementation("net.java.dev.jna:jna:5.13.0@aar")
}
