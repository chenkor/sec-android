import java.util.Properties

plugins {
    id("com.android.application")
}

/**
 * Signing credentials. Environment variables win over keystore.properties so CI
 * and release machines never need the passwords written to disk. Keep the
 * properties file only for local convenience; it must stay out of version
 * control (see .gitignore).
 */
val keystorePropertiesFile = rootProject.file("keystore.properties")
val keystoreProperties = Properties()
if (keystorePropertiesFile.exists()) {
    keystorePropertiesFile.inputStream().use { keystoreProperties.load(it) }
}

fun signingValue(env: String, prop: String): String? =
    System.getenv(env) ?: keystoreProperties[prop] as String?

val signingStoreFile = signingValue("SEC_KEYSTORE_FILE", "storeFile")
val signingStorePassword = signingValue("SEC_KEYSTORE_PASSWORD", "storePassword")
val signingKeyAlias = signingValue("SEC_KEY_ALIAS", "keyAlias")
val signingKeyPassword = signingValue("SEC_KEY_PASSWORD", "keyPassword")

val hasReleaseSigning =
    signingStoreFile != null &&
        signingStorePassword != null &&
        signingKeyAlias != null &&
        signingKeyPassword != null &&
        rootProject.file(signingStoreFile).exists()

android {
    namespace = "com.sec.vault"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.sec.vault"
        minSdk = 26
        targetSdk = 35
        versionCode = 112
        versionName = "1.0.0-beta.12"
        vectorDrawables.useSupportLibrary = true

        ndk {
            abiFilters += listOf("armeabi-v7a", "arm64-v8a", "x86", "x86_64")
        }
    }

    signingConfigs {
        create("release") {
            if (hasReleaseSigning) {
                storeFile = rootProject.file(signingStoreFile!!)
                storePassword = signingStorePassword
                keyAlias = signingKeyAlias
                keyPassword = signingKeyPassword
                enableV1Signing = false
                enableV2Signing = true
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
            isMinifyEnabled = false
        }
        release {
            isMinifyEnabled = true
            // Resource shrinker runs after R8. Skip for faster iteration; size hit is small.
            isShrinkResources = false
            isDebuggable = false
            isJniDebuggable = false
            // Never silently fall back to the debug key: it is a well-known
            // keypair, so a debug-signed "release" is trivially impersonated.
            // Without credentials the build produces an unsigned APK instead.
            signingConfig = if (hasReleaseSigning) signingConfigs.getByName("release") else null
            // Non-optimize rules: still minify/obfuscate, ~30. 50% less R8 time than -optimize.
            proguardFiles(
                getDefaultProguardFile("proguard-android.txt"),
                "proguard-rules.pro"
            )
        }
        // Quick USB installs while iterating: no R8, and deliberately *not*
        // release-signed or release-named, so it can never be mistaken for a
        // shippable build or installed over the real one.
        create("releaseFast") {
            initWith(getByName("release"))
            applicationIdSuffix = ".fast"
            versionNameSuffix = "-fast"
            isMinifyEnabled = false
            isShrinkResources = false
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += listOf("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        viewBinding = true
        buildConfig = true
    }

    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
        resources {
            excludes += setOf(
                "META-INF/DEPENDENCIES",
                "META-INF/LICENSE",
                "META-INF/LICENSE.txt",
                "META-INF/LICENSE.md",
                "META-INF/NOTICE",
                "META-INF/NOTICE.txt",
                "META-INF/NOTICE.md",
                "META-INF/*.kotlin_module",
                "META-INF/INDEX.LIST",
                "META-INF/versions/**"
            )
        }
    }

    lint {
        abortOnError = false
        checkReleaseBuilds = true
    }
}

dependencies {
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.constraintlayout:constraintlayout:2.1.4")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.security:security-crypto:1.1.0-alpha07")
    implementation("androidx.biometric:biometric:1.1.0")
    implementation("androidx.camera:camera-camera2:1.3.4")
    implementation("androidx.camera:camera-lifecycle:1.3.4")
    implementation("androidx.camera:camera-view:1.3.4")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.google.code.gson:gson:2.11.0")
    implementation("com.google.zxing:core:3.5.3")
    implementation("com.journeyapps:zxing-android-embedded:4.3.0")
    implementation("fr.acinq.secp256k1:secp256k1-kmp-jni-android:0.15.0")
    implementation("org.bouncycastle:bcprov-jdk18on:1.78.1")

    // Embedded Tor (no Orbot). SOCKS/HTTP tunnel inside the APK
    implementation("info.guardianproject:tor-android:0.4.8.17")
    implementation("info.guardianproject:jtorctl:0.4.5.7")
    implementation("androidx.localbroadcastmanager:localbroadcastmanager:1.1.0")
}
