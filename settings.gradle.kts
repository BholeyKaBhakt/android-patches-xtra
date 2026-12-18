rootProject.name = "android-patches-xtra"

pluginManagement {
    repositories {
        gradlePluginPortal()
        google()
    }
}

plugins {
    id("software.morphe.patches") version "2.3.1"
}

// Shared R8 rules across all extensions. We need R8 to strip the kotlin-stdlib
// that lands on the extension's runtime classpath (transitively via AGP) so the
// produced DEX contains only the shim classes.
configure<app.morphe.patches.gradle.SettingsExtension> {
    extensions {
        proguardFiles(rootProject.projectDir.resolve("extensions/extension.pro").toString())
    }
}
