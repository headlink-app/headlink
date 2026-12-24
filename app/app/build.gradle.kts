import java.util.Properties

// :app — la app Android: protocolo con el autoradio, encoder, dashboard del auto y puente con Shizuku.
plugins {
    alias(libs.plugins.android.application)
}

// Preferencias locales que no se versionan (ver AppCatalog): `app/local.properties`.
val localProps = Properties().apply {
    rootProject.file("local.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) }
}
fun localProp(key: String) = (localProps.getProperty(key) ?: "").replace("\\", "").replace("\"", "")

android {
    namespace = "headlink.app"
    compileSdk = 37

    defaultConfig {
        applicationId = "app.headlink"
        minSdk = 26
        targetSdk = 36
        // En CI la versión sale del tag (`v0.2.0` → 0.2.0) y del número de ejecución.
        versionCode = System.getenv("VERSION_CODE")?.toIntOrNull() ?: 1
        versionName = System.getenv("VERSION_NAME") ?: "0.1.0-dev"
        buildConfigField("String", "EXTRA_YOUTUBE", "\"${localProp("headlink.youtube")}\"")
        // Última versión publicada (UpdateCheck). `headlink.updateUrl` en local.properties la cambia para probar.
        buildConfigField("String", "UPDATE_URL", "\"${localProp("headlink.updateUrl").ifEmpty { "https://headlink-app.dev/version.json" }}\"")
        // Listas de emisoras por país (RadioStations); `headlink.radioUrl` la cambia para probar.
        buildConfigField("String", "RADIO_URL", "\"${localProp("headlink.radioUrl").ifEmpty { "https://headlink-app.dev/radio/" }}\"")
        buildConfigField("String", "TV_URL", "\"${localProp("headlink.tvUrl").ifEmpty { "https://headlink-app.dev/tv/" }}\"")
        buildConfigField("String", "EXTRA_YT_MUSIC", "\"${localProp("headlink.ytMusic")}\"")
    }

    // Firma de releases solo en CI, con secretos del repositorio (ver .github/workflows/release.yml).
    val keystore = System.getenv("SIGNING_KEYSTORE")?.let { file(it) }?.takeIf { it.exists() }
    signingConfigs {
        if (keystore != null) create("release") {
            storeFile = keystore
            storePassword = System.getenv("SIGNING_STORE_PASSWORD")
            keyAlias = System.getenv("SIGNING_KEY_ALIAS")
            keyPassword = System.getenv("SIGNING_KEY_PASSWORD")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release")
        }
    }

    // El motor de MapLibre (ADR 0022): solo para teléfonos de verdad y comprimido, para que el APK pese menos.
    defaultConfig.ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
    packaging.jniLibs.useLegacyPackaging = true

    buildFeatures {
        aidl = true
        buildConfig = true
    }

    // Solo en el perfil principal: `adb install` instala en todos los perfiles y en el Samsung aparecía una segunda
    // copia en Dual Messenger (usuario 95), con su propio Shizuku/permiso de notificaciones sin configurar.
    installation {
        installOptions += listOf("--user", "0")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation(project(":core:protocol"))
    implementation(project(":core:transport"))
    // Shizuku: permisos de shell para abrir apps (YouTube, Maps…) en la pantalla del auto (ADR 0005).
    implementation(libs.shizuku.api)
    implementation(libs.shizuku.provider)
    // Decodificador del código QR del radio (modo «red del radio», QrScanActivity): ZXing core, Apache 2.0, Java puro.
    implementation(libs.zxing.core)
    // Biblioteca y búsqueda de las apps de música que las comparten (MusicLibrary, ADR 0013): AndroidX, Apache 2.0.
    implementation(libs.androidx.media)
    // Reproductor de la Headapp «Radio» (RadioService, ADR 0016): Media3 (ExoPlayer), Google, Apache 2.0.
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.exoplayer.hls)
    // Mapa de la Headapp «Mapa» (MapPanel, ADR 0022): MapLibre Native, BSD de 2 cláusulas.
    implementation(libs.maplibre)
    // La que ya trae MapLibre, en su misma versión: para contar los datos que baja (DataUsage).
    implementation(libs.okhttp)

    testImplementation(libs.kotlin.test)
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20250517") // el android.jar de los tests solo trae la firma
}
