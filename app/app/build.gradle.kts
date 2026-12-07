// :app — la app Android: protocolo con el autoradio, encoder, dashboard del auto y puente con Shizuku.
plugins {
    alias(libs.plugins.android.application)
}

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

    buildFeatures {
        aidl = true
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

    testImplementation(libs.kotlin.test)
    testImplementation("junit:junit:4.13.2")
}
