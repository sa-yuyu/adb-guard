import java.io.FileInputStream
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val localProps = Properties().apply {
    val file = rootProject.file("local.properties")
    if (file.isFile) {
        FileInputStream(file).use { load(it) }
    }
}

val signingStoreFile = System.getenv("ADBGUARD_STORE_FILE")
    ?: System.getenv("CHROMIX_STORE_FILE")
    ?: localProps.getProperty("signing.storeFile")
val signingStorePassword = System.getenv("ADBGUARD_STORE_PASSWORD")
    ?: System.getenv("CHROMIX_STORE_PASSWORD")
    ?: localProps.getProperty("signing.storePassword")
val signingKeyAlias = System.getenv("ADBGUARD_KEY_ALIAS")
    ?: System.getenv("CHROMIX_KEY_ALIAS")
    ?: localProps.getProperty("signing.keyAlias")
val signingKeyPassword = System.getenv("ADBGUARD_KEY_PASSWORD")
    ?: System.getenv("CHROMIX_KEY_PASSWORD")
    ?: localProps.getProperty("signing.keyPassword")

android {
    namespace = "com.adbguard.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.adbguard.app"
        minSdk = 29
        targetSdk = 35
        versionCode = (project.findProperty("adbguard.versionCode") as? String)?.toIntOrNull() ?: 1
        versionName = (project.findProperty("adbguard.versionName") as? String)?.takeIf { it.isNotBlank() } ?: "1.0.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    val hasReleaseSigning = !signingStoreFile.isNullOrBlank() &&
        file(signingStoreFile).isFile &&
        !signingStorePassword.isNullOrBlank() &&
        !signingKeyAlias.isNullOrBlank() &&
        !signingKeyPassword.isNullOrBlank()

    if (hasReleaseSigning) {
        signingConfigs {
            create("release") {
                storeFile = file(signingStoreFile!!)
                storePassword = signingStorePassword
                keyAlias = signingKeyAlias
                keyPassword = signingKeyPassword
            }
        }
    }

    buildTypes {
        debug {
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
        aidl = true
        buildConfig = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    androidTestImplementation(composeBom)

    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.activity:activity-compose:1.9.3")

    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("com.github.topjohnwu.libsu:core:6.0.0")
    implementation("com.github.topjohnwu.libsu:service:6.0.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0")

    debugImplementation("androidx.compose.ui:ui-tooling")
}
