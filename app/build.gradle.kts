plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// D90: the release key and its password live outside the repo — see README, Build.
// A machine without them cannot make a release at all — an unsigned or differently signed release would not
// install over the phone's copy.
val releaseStore: String? = providers.gradleProperty("SCT_RELEASE_STORE_FILE").orNull

android {
    namespace = "com.yorahm"
    compileSdk = 37

    defaultConfig {
        // D184: the reverse of the product's domain (yorahm.com), set before the first release — changing it later
        // makes it a different app to the phone.
        applicationId = "com.yorahm"
        // 34 = the first release with the specialUse foreground service type (D52); the phone runs Android 16.
        minSdk = 34
        // 36, not 37: the app was tried on 36 on a phone; raise it with a check of the 37 behaviour changes.
        targetSdk = 36
        versionCode = 6
        versionName = "0.3.0"
    }

    signingConfigs {
        create("release") {
            if (releaseStore != null) {
                storeFile = file(releaseStore)
                storePassword = providers.gradleProperty("SCT_RELEASE_STORE_PASSWORD").get()
                keyAlias = providers.gradleProperty("SCT_RELEASE_KEY_ALIAS").get()
                keyPassword = providers.gradleProperty("SCT_RELEASE_STORE_PASSWORD").get()
                storeType = "pkcs12"
            }
        }
    }
    buildTypes {
        release {
            signingConfig = signingConfigs.getByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { compose = true }
    // D161: the languages the app has, for the phone's per-app language setting and the app's own picker.
    androidResources { generateLocaleConfig = true }
    // The BouncyCastle jars (D89) carry duplicate license files. The in-app notice (D217) includes the license texts.
    packaging {
        resources.excludes += setOf("META-INF/LICENSE.md", "META-INF/NOTICE.md", "META-INF/versions/9/OSGI-INF/MANIFEST.MF")
    }
}

// The small session system of the contract's tests, for a debug build that is asked to know it (debug/…/Systems.kt). No release has it.
abstract class SmallSystem : DefaultTask() {
    @get:InputFile abstract val adapter: RegularFileProperty
    @get:OutputDirectory abstract val into: DirectoryProperty
    @TaskAction fun copy() { adapter.get().asFile.copyTo(into.file("contract/small.py").get().asFile, overwrite = true) }
}
val smallSystem = tasks.register<SmallSystem>("smallSystem") { adapter = rootDir.resolve("core/src/test/resources/contract/small.py") }
androidComponents.onVariants(androidComponents.selector().withBuildType("debug")) { it.sources.resources?.addGeneratedSourceDirectory(smallSystem, SmallSystem::into) }

// D66: a release APK is only packaged after the ledger and the dependency vulnerability check pass. packageRelease,
// not assembleRelease, because every path to a release APK (bundle, install) goes through packaging.
val releaseGate = tasks.register<Exec>("releaseGate") {
    description = "Decision ledger + OSV dependency check before a release is packaged (D66, D77)"
    workingDir = rootDir
    commandLine("sh", "-c", "python3 -m ledger && tools/osv-scan.sh scan")
    // The ledger and the OSV script stay in the private development repo (D171): a public clone has neither and
    // builds a release without this gate. The development repo always has ledger/, so there it always runs.
    onlyIf { rootDir.resolve("ledger").isDirectory }
}
tasks.matching { it.name == "packageRelease" }.configureEach { dependsOn(releaseGate) }
tasks.matching { it.name == "preReleaseBuild" }.configureEach {
    doFirst { check(releaseStore != null) { "SCT_RELEASE_STORE_FILE is not set (~/.gradle/gradle.properties) — see README, Build" } }
}

// STRICT: a configuration with no lock state fails instead of resolving freely.
dependencyLocking {
    lockAllConfigurations()
    lockMode.set(LockMode.STRICT)
}

dependencies {
    // Android lint runs its own tool classpath (not in the APK); same fixed releases as the plugin classpath (D77).
    constraints {
        listOf(
            libs.tooling.guava, libs.tooling.commons.lang3, libs.tooling.httpclient,
            libs.tooling.bouncycastle.prov, libs.tooling.bouncycastle.pkix, libs.tooling.bouncycastle.util,
        ).forEach { add("androidLintTool", it) }
    }
    implementation(project(":core"))
    implementation(project(":ssh"))
    implementation(project(":watch"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
}
