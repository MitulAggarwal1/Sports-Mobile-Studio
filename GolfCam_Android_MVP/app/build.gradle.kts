import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val developmentProvisioning = Properties().apply {
    rootProject.file("development-provisioning.properties").inputStream().use { load(it) }
}
val developmentSetupPassword = developmentProvisioning.getProperty("GOLFCAM_SETUP_PASSWORD", "")

android {
    namespace = "com.golfcam.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.golfcam.app"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
        buildConfigField("boolean", "DEVELOPMENT_SETUP_CREDENTIAL_ENABLED", "false")
        buildConfigField("String", "DEVELOPMENT_SETUP_PASSWORD", "\"\"")
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    buildTypes {
        debug {
            val escapedSetupPassword = developmentSetupPassword
            .replace("\\", "\\\\")
            .replace("\"", "\\\"")
            buildConfigField("boolean", "DEVELOPMENT_SETUP_CREDENTIAL_ENABLED", "true")
            buildConfigField("String", "DEVELOPMENT_SETUP_PASSWORD", "\"$escapedSetupPassword\"")
        }
        release {
            // Production must use per-device QR/pairing credentials, never this shared MVP secret.
            buildConfigField("boolean", "DEVELOPMENT_SETUP_CREDENTIAL_ENABLED", "false")
            buildConfigField("String", "DEVELOPMENT_SETUP_PASSWORD", "\"\"")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2026.06.00")
    implementation(composeBom)
    androidTestImplementation(composeBom)

    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    debugImplementation("androidx.compose.ui:ui-tooling")

    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.2")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.2")
    implementation("androidx.navigation:navigation-compose:2.9.2")
    implementation("androidx.datastore:datastore-preferences:1.1.7")

    val media3Version = "1.10.1"
    implementation("androidx.media3:media3-exoplayer:$media3Version")
    implementation("androidx.media3:media3-exoplayer-rtsp:$media3Version")
    implementation("androidx.media3:media3-ui:$media3Version")
    implementation("androidx.media3:media3-transformer:$media3Version")
    implementation("androidx.media3:media3-effect:$media3Version")

    implementation("com.squareup.retrofit2:retrofit:2.11.0")
    implementation("com.squareup.retrofit2:converter-moshi:2.11.0")
    implementation("com.squareup.moshi:moshi-kotlin:1.15.2")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.google.android.gms:play-services-code-scanner:16.1.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
}

tasks.register("verifyReleaseHasNoUniversalSetupCredential") {
    group = "verification"
    description = "Fails if the development setup password is packaged in a release APK."
    dependsOn("assembleRelease")
    doLast {
        if (developmentSetupPassword.isNotEmpty()) {
            val apk = layout.buildDirectory.file("outputs/apk/release/app-release-unsigned.apk").get().asFile
            val forbidden = developmentSetupPassword.toByteArray(Charsets.UTF_8)
            val packaged = zipTree(apk).files.filter { it.isFile }.any { entry ->
                val bytes = entry.readBytes()
                var found = false
                search@ for (start in 0..(bytes.size - forbidden.size).coerceAtLeast(-1)) {
                    for (offset in forbidden.indices) {
                        if (bytes[start + offset] != forbidden[offset]) continue@search
                    }
                    found = true
                    break
                }
                found
            }
            check(!packaged) { "Release APK contains the universal development setup credential." }
        }
    }
}
