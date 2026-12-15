/*
 *
 *  * Copyright (C) ${YEAR} Gauthier Le Bartz Lyan (Tritbool)
 *  * euc_ble_library — version 1.3.0 — licence GPL-3.0
 *  * https://github.com/Tritbool/euc_ble_library
 *
 */

// Plugins shared by several modules are declared once here so that every module
// uses the same plugin classloader (avoids "Kotlin Gradle plugin loaded multiple times").
// KGP, Dokka, vanniktech and Sonar integrate with AGP, so AGP must live in this root
// classloader too. It is only added when Android is included, so the pure core can be
// built without access to Google's Maven repository (-Peuc.includeAndroid=false).
buildscript {
    repositories {
        mavenCentral()
        gradlePluginPortal()
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("androidx.*")
                includeGroupByRegex("com\\.google\\.android.*")
                includeGroupByRegex("com\\.google\\.testing.*")
            }
        }
    }
    dependencies {
        if ((findProperty("euc.includeAndroid") as String?)?.toBoolean() != false) {
            val agpVersion = providers.gradleProperty("euc.androidGradlePluginVersion").getOrElse("9.1.0")
            classpath("com.android.tools.build:gradle:$agpVersion")
        }
    }
}

plugins {
    kotlin("jvm") version "2.4.20" apply false
    kotlin("multiplatform") version "2.4.20" apply false
    id("org.jetbrains.dokka") version "2.3.0"
    id("com.vanniktech.maven.publish") version "0.37.0" apply false
    id("org.sonarqube") version "7.5.0.8588"
}

val newVersion = providers.gradleProperty("newVersion").orNull

if (newVersion != null) {
    require(Regex("\\d+\\.\\d+\\.\\d+(-[\\w.]+)?").matches(newVersion)) {
        "Invalid -PnewVersion=$newVersion, expected a semver-like value such as 1.4.0"
    }
    val gradleProperties = rootProject.file("gradle.properties")
    gradleProperties.writeText(
        gradleProperties.readText()
            .replace(Regex("(?m)^libraryVersion=.*$"), "libraryVersion=$newVersion")
            .replace(Regex("(?m)^(#  \\* euc_ble_library — version )\\d+\\.\\d+\\.\\d+"), "\$1$newVersion")
    )
}

allprojects {
    group = "io.github.tritbool"
    version = newVersion ?: providers.gradleProperty("libraryVersion").get()

    plugins.withType<org.jetbrains.kotlin.gradle.targets.js.nodejs.NodeJsPlugin> {
        extensions.configure<org.jetbrains.kotlin.gradle.targets.js.nodejs.NodeJsEnvSpec> {
            download.set(false)
        }
    }
}

val includeAndroid = providers.gradleProperty("euc.includeAndroid").getOrElse("true").toBoolean()

tasks.register("bumpVersion") {
    group = "publishing"
    description = "Bumps libraryVersion in gradle.properties and regenerates the Kotlin/JS package lock. Usage: ./gradlew bumpVersion -PnewVersion=1.4.0"
    if (newVersion != null) {
        dependsOn("kotlinUpgradePackageLock")
    }
    doLast {
        require(newVersion != null) {
            "Missing -PnewVersion, e.g.: ./gradlew bumpVersion -PnewVersion=1.4.0"
        }
    }
}

dependencies {
    dokka(project(":euc-ble-protocols"))
    dokka(project(":euc-ble-session"))
    dokka(project(":euc-ble-core"))
    if (includeAndroid) {
        dokka(project(":euc-ble-android"))
    }
}

dokka {
    moduleName.set("EUC BLE Library")
    dokkaPublications.html {
        outputDirectory.set(layout.buildDirectory.dir("dokka/html"))
    }
}

sonar {
    properties {
        property("sonar.projectKey", "tritbool-github_euc-ble-library")
        property("sonar.organization", "tritbool-github")
        property("sonar.host.url", "https://sonarcloud.io")
        property(
            "sonar.coverage.exclusions",
            "**/exceptions/**,**/integration/**,**/EucBleClient.kt"
        )
    }
}
