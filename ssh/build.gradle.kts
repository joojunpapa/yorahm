import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
}

// D84: the only module that knows the SSH library. Pure JVM like core, so the live test runs on the PC.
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
    api(libs.kotlinx.coroutines.core)
    implementation(libs.sshj)
    // sshj asks for BouncyCastle 1.84; these direct pins win the version conflict and the lock keeps them (D89).
    implementation(libs.bouncycastle.prov)
    implementation(libs.bouncycastle.pkix)
    // Pairing messages (D94) are small JSON lines; the tree API needs no compiler plugin.
    implementation(libs.kotlinx.serialization.json)
    testImplementation(libs.kotlin.test.junit5)
}

tasks.test {
    useJUnitPlatform()
    // Live test against the three machines runs only when asked: SCT_LIVE=1 ./gradlew :ssh:test
    environment("SCT_LIVE", System.getenv("SCT_LIVE") ?: "")
    testLogging { showStandardStreams = true }
}
