pluginManagement {
    repositories {
        google()
        gradlePluginPortal()
        mavenCentral()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "sct"
// D75: modules sit directly under the repo root.
// watch = connection supervision and alert logic, pure Kotlin like core so it is tested on the PC (D38).
include(":core", ":ssh", ":watch", ":app")
