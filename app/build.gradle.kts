plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// En GitHub Actions cada compilación sube el número de versión.
val numeroCompilacion = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()

android {
    namespace = "mx.nopal.bienchipocludo"
    compileSdk = 34

    defaultConfig {
        applicationId = "mx.nopal.bienchipocludo"
        minSdk = 22
        targetSdk = 34
        versionCode = numeroCompilacion
        versionName = "1.0.$numeroCompilacion"
        // Clave de YouTube Data API v3 (secreto YOUTUBE_API_KEY en GitHub). Vacía = se pide en la app.
        val claveYoutube = (System.getenv("YOUTUBE_API_KEY") ?: "").replace("\"", "")
        buildConfigField("String", "YOUTUBE_API_KEY", "\"$claveYoutube\"")
        // Inicio de sesión estilo tele (ID de cliente OAuth tipo "TV y dispositivos de entrada limitada").
        val clienteOauth = (System.getenv("YOUTUBE_OAUTH_CLIENT_ID") ?: "").replace("\"", "")
        val secretoOauth = (System.getenv("YOUTUBE_OAUTH_CLIENT_SECRET") ?: "").replace("\"", "")
        buildConfigField("String", "YOUTUBE_OAUTH_CLIENT_ID", "\"$clienteOauth\"")
        buildConfigField("String", "YOUTUBE_OAUTH_CLIENT_SECRET", "\"$secretoOauth\"")
    }

    signingConfigs {
        create("propia") {
            storeFile = file("bienchipocludo-release.jks")
            storePassword = System.getenv("ANDROID_KEYSTORE_PASSWORD") ?: ""
            keyAlias = "bienchipocludo"
            keyPassword = System.getenv("ANDROID_KEY_PASSWORD") ?: ""
        }
    }

    buildTypes {
        getByName("release") {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("propia")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        buildConfig = true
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
