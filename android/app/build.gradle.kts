import java.util.Properties

// Release signing: CI passes the key through environment variables (from repo secrets);
// locally you can drop key.properties + the .jks into android/. Without either, builds use the debug key.
val keyProps = Properties().apply {
    val f = rootProject.file("key.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
val releaseStore: String? = System.getenv("XBEAM_KEYSTORE_PATH")
    ?: keyProps.getProperty("storeFile")?.let { rootProject.file(it).absolutePath }
val releasePassword: String? = System.getenv("XBEAM_KEYSTORE_PASSWORD")?.takeIf { it.isNotEmpty() }
    ?: keyProps.getProperty("storePassword")
val hasReleaseKey = releaseStore != null && file(releaseStore).exists() && releasePassword != null

plugins {
    id("com.android.application")
    // The Flutter Gradle Plugin must be applied after the Android and Kotlin Gradle plugins.
    id("dev.flutter.flutter-gradle-plugin")
}

android {
    namespace = "app.beam.share"
    compileSdk = flutter.compileSdkVersion
    ndkVersion = flutter.ndkVersion

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    defaultConfig {
        applicationId = "app.beam.share"
        minSdk = 29
        targetSdk = flutter.targetSdkVersion
        versionCode = flutter.versionCode
        versionName = flutter.versionName
    }

    signingConfigs {
        if (hasReleaseKey) {
            create("release") {
                storeFile = file(releaseStore!!)
                storePassword = releasePassword
                keyAlias = System.getenv("XBEAM_KEY_ALIAS")?.takeIf { it.isNotEmpty() } ?: keyProps.getProperty("keyAlias") ?: "xbeam"
                keyPassword = releasePassword
            }
        }
    }

    buildTypes {
        release {
            // Same key every build = updates install over the old app.
            signingConfig = signingConfigs.getByName(if (hasReleaseKey) "release" else "debug")
        }
    }

    androidResources {
        // the laptop web UI is served straight from assets
        noCompress += listOf("woff2", "js", "css", "html", "svg")
    }
}

kotlin {
    compilerOptions {
        jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17
    }
}

flutter {
    source = "../.."
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-ktx:1.10.1")
    implementation("androidx.fragment:fragment-ktx:1.8.5")
    implementation("com.google.zxing:core:3.5.3")
}
