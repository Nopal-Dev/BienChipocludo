plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// En GitHub Actions cada compilación sube el número de versión,
// así la Fire TV instala la nueva encima de la anterior.
val numeroCompilacion = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()

android {
    namespace = "mx.nopal.bienchipocludo"
    compileSdk = 34

    defaultConfig {
        applicationId = "mx.nopal.bienchipocludo"
        minSdk = 22          // Fire OS 5 (Fire TV más viejas)
        targetSdk = 34
        versionCode = numeroCompilacion
        versionName = "1.0.$numeroCompilacion"
    }

    // Llave fija para que las actualizaciones se instalen sin desinstalar.
    // Es una app personal para instalar a mano; no se publica en tiendas.
    signingConfigs {
        create("propia") {
            storeFile = file("tele.keystore")
            storePassword = "teleabierta"
            keyAlias = "tele"
            keyPassword = "teleabierta"
        }
    }

    buildTypes {
        getByName("release") {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("propia")
        }
        getByName("debug") {
            signingConfig = signingConfigs.getByName("propia")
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
    val media3 = "1.4.1"
    implementation("androidx.media3:media3-exoplayer:$media3")
    implementation("androidx.media3:media3-exoplayer-hls:$media3")
    implementation("androidx.media3:media3-ui:$media3")

    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.4")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("io.coil-kt:coil:2.7.0")
}
