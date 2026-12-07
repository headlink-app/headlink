// :core:transport — daemon ADB sobre AOA y utilidades de red, en Kotlin puro (sin Android).
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    explicitApi()
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(project(":core:protocol"))
    testImplementation(libs.kotlin.test)
}

tasks.test {
    useJUnitPlatform()
}
