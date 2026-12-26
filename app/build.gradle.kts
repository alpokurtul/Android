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
        versionCode = 6
        versionName = "0.6"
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

dependencies {
    // ServiceCompat, NotificationCompat, ContextCompat
    implementation("androidx.core:core:1.13.1")
    // LifecycleService: kamera bağlaması için yaşam döngüsü sahibi servis
    implementation("androidx.lifecycle:lifecycle-service:2.8.7")

    // Ön kamera görüntü analizi
    val cameraxVersion = "1.3.4"
    implementation("androidx.camera:camera-core:$cameraxVersion")
    implementation("androidx.camera:camera-camera2:$cameraxVersion")
    implementation("androidx.camera:camera-lifecycle:$cameraxVersion")

    // Yüz ve göz algılama (baş yönü, göz açıklığı)
    implementation("com.google.mlkit:face-detection:16.1.7")
}
