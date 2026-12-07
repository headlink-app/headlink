// :tools:fake-car — simula al autoradio contra los servidores del teléfono (vía `adb forward`) y guarda el video.
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
    application
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

dependencies {
    implementation(project(":core:protocol"))
}

application {
    mainClass.set("headlink.fakecar.MainKt")
    // Pellizco del touchpad en el visor (Viewer): API de gestos de Apple, interna del JDK.
    applicationDefaultJvmArgs = listOf("--add-exports=java.desktop/com.apple.eawt.event=ALL-UNNAMED")
}
