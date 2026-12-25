plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// CI'da imza anahtarı secret'lardan gelir (KEYSTORE_PATH, KEYSTORE_PASSWORD, KEY_ALIAS, KEY_PASSWORD).
// Yoksa debug anahtarı kullanılır; ama o anahtar her CI çalışmasında değiştiği için
// güncelleme kurulumları başarısız olur.
val ciKeystore: String? = System.getenv("KEYSTORE_PATH")

android {
    namespace = "com.example.adapaneli"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.example.adapaneli"
        minSdk = 26
        targetSdk = 34
        versionCode = 2
        versionName = "0.2"
    }

    signingConfigs {
        create("ci") {
            ciKeystore?.let { path ->
                storeFile = file(path)
                storePassword = System.getenv("KEYSTORE_PASSWORD")
                keyAlias = System.getenv("KEY_ALIAS")
                keyPassword = System.getenv("KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        getByName("debug") {
            signingConfig = if (ciKeystore != null) {
                signingConfigs.getByName("ci")
            } else {
                signingConfigs.getByName("debug")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }
}
