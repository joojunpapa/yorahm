plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.serialization) apply false
}

// D77: lock the plugin classpath too (writes buildscript-gradle.lockfile), and raise the build-tool libraries AGP
// brings with known issues to their fixed releases (OSV 2026-12-01). They run on this PC at build time only.
buildscript {
    configurations.classpath { resolutionStrategy.activateDependencyLocking() }
    dependencies {
        constraints {
            listOf(
                libs.tooling.guava, libs.tooling.commons.lang3, libs.tooling.jose4j, libs.tooling.jdom2,
                libs.tooling.bouncycastle.prov, libs.tooling.bouncycastle.pkix, libs.tooling.bouncycastle.util,
            ).forEach { classpath(it) }
        }
    }
}
