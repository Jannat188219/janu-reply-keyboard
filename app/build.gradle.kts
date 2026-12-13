plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// One fixed signing key for every build (local and CI), so a new APK installs as an UPDATE over the
// old one. The key comes from environment variables: CI fills them from repo secrets, and
// janu-keys/build-signed.sh on the box fills them from the saved keystore.
// Without them the build falls back to the debug key (fine for quick tests, but such an APK can
// NOT update an app that was signed with the real key).
val keystorePath: String? = System.getenv("KEYSTORE_PATH")
val hasReleaseKey = !keystorePath.isNullOrBlank() && file(keystorePath!!).exists()
if (!hasReleaseKey) {
    logger.warn("WARNING: no release keystore (KEYSTORE_PATH). Signing with the debug key; this APK will not update a release-signed install.")
}

// versionCode always goes up: (major*10000 + minor*100 + patch) * 1000 + build number.
// 1.0.3 -> 10003000. CI passes BUILD_NUMBER (the run number) so rebuilds of the same version also go up.
fun versionCodeFor(name: String): Int {
    val p = name.split(".").map { it.toInt() }
    val build = (System.getenv("BUILD_NUMBER") ?: "0").toInt().coerceIn(0, 999)
    return (p[0] * 10000 + p[1] * 100 + p[2]) * 1000 + build
}

android {
    namespace = "com.janu.reply"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.janu.reply"
        minSdk = 26
        targetSdk = 34
        versionName = "1.0.3"
        versionCode = versionCodeFor(versionName!!)
    }

    signingConfigs {
        if (hasReleaseKey) {
            create("release") {
                storeFile = file(keystorePath!!)
                storePassword = System.getenv("KEYSTORE_PASSWORD")
                keyAlias = System.getenv("KEY_ALIAS")
                keyPassword = System.getenv("KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        debug {
            // Debug builds use the same key too, so every APK from this box updates cleanly.
            if (hasReleaseKey) signingConfig = signingConfigs.getByName("release")
        }
        release {
            isMinifyEnabled = false
            signingConfig = if (hasReleaseKey) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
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
}
