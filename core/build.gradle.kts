import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

// D38: pure Kotlin — no Android plugin or dependency here, so the logic can later move to Kotlin Multiplatform.
// Target JVM 17 (what Android tooling consumes) with the build JDK's -release flag instead of a toolchain:
// toolchain auto-download is deprecated in Gradle 9 and would add a resolver plugin to trust.
kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
        freeCompilerArgs.add("-Xjdk-release=17")
    }
}
java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

// STRICT: a configuration with no lock state fails instead of resolving freely.
dependencyLocking {
    lockAllConfigurations()
    lockMode.set(LockMode.STRICT)
}

dependencies {
    implementation(libs.kotlinx.serialization.json)
    testImplementation(libs.kotlin.test.junit5)
}

tasks.test { useJUnitPlatform() }
