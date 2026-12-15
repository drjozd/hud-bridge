/*
 * Copyright 2026 UsuCap.io
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

// Release signing. The key and its password never live in this project: make-release.ps1 asks for the password
// and passes it on as environment variables for that one build.
val keystorePath: String? = System.getenv("OBD_BRIDGE_KEYSTORE")

// Public details: privacy page, website, support address and the GitHub repository the update check asks.
val release = Properties().apply { file("release.properties").inputStream().use { load(it) } }
fun public(key: String) = "\"${release.getProperty(key, "")}\""

android {
    namespace = "app.obdhud.bridge"
    compileSdk = 36

    defaultConfig {
        applicationId = "app.obdhud.bridge"
        // Android 12: from here on, Bluetooth scanning needs no location permission.
        minSdk = 31
        targetSdk = 36
        // major * 10000 + minor * 100 + patch, so fixes 1.1.1 to 1.1.99 fit between 1.1.0 and 1.2.0.
        versionCode = 10100
        versionName = "1.1.0"
        buildConfigField("String", "PRIVACY_URL", public("privacyUrl"))
        buildConfigField("String", "WEBSITE", public("website"))
        buildConfigField("String", "SUPPORT_EMAIL", public("supportEmail"))
        buildConfigField("String", "DEVELOPER", public("developer"))
        buildConfigField("String", "UPDATE_REPO", public("updateRepo"))
    }

    signingConfigs {
        if (keystorePath != null) create("release") {
            storeFile = file(keystorePath)
            storePassword = System.getenv("OBD_BRIDGE_STORE_PASSWORD")
            keyAlias = System.getenv("OBD_BRIDGE_KEY_ALIAS") ?: "obd-bridge"
            keyPassword = System.getenv("OBD_BRIDGE_KEY_PASSWORD") ?: System.getenv("OBD_BRIDGE_STORE_PASSWORD")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    androidResources {
        @Suppress("UnstableApiUsage")
        localeFilters += "en"
    }
    // Given out as an APK on GitHub: leave out the dependency block that only Google Play can read.
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }
}

kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

dependencies {
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.activity.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.androidx.core.ktx)
    implementation(libs.kotlinx.coroutines.android)

    testImplementation(libs.junit)
    testImplementation(libs.json)
    testImplementation(libs.kotlinx.coroutines.test)
}
