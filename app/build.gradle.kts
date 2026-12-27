plugins {
    id("com.android.application")
}

val releaseStoreFile: String? =
    providers.gradleProperty("ANDROID_KEYSTORE_FILE").orNull ?: System.getenv("ANDROID_KEYSTORE_FILE")
val releaseStorePassword: String =
    providers.gradleProperty("ANDROID_KEYSTORE_PASSWORD").orNull ?: System.getenv("ANDROID_KEYSTORE_PASSWORD").orEmpty()
val releaseKeyAlias: String =
    providers.gradleProperty("ANDROID_KEY_ALIAS").orNull ?: System.getenv("ANDROID_KEY_ALIAS").orEmpty()
val releaseKeyPassword: String =
    providers.gradleProperty("ANDROID_KEY_PASSWORD").orNull ?: System.getenv("ANDROID_KEY_PASSWORD").orEmpty()
val requireReleaseSigning: Boolean =
    (providers.gradleProperty("REQUIRE_RELEASE_SIGNING").orNull
        ?: System.getenv("REQUIRE_RELEASE_SIGNING")) == "true"
val hasReleaseSigning: Boolean =
    !releaseStoreFile.isNullOrBlank() && file(releaseStoreFile).exists() &&
        releaseStorePassword.isNotBlank() && releaseKeyAlias.isNotBlank() &&
        releaseKeyPassword.isNotBlank()

if (requireReleaseSigning && !hasReleaseSigning) {
    throw GradleException(
        "Release signing is required: provide ANDROID_KEYSTORE_FILE, ANDROID_KEYSTORE_PASSWORD, " +
            "ANDROID_KEY_ALIAS and ANDROID_KEY_PASSWORD."
    )
}

android {
    namespace = "com.hyperos.volumecontrol"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.hyperos.volumecontrol"
        minSdk = 29
        targetSdk = 34
        versionCode = 10
        versionName = "1.1.9"

        buildConfigField("String", "GITHUB_REPO", "\"54875644/HyperOS-VolumeControl\"")
        buildConfigField("String", "RELEASE_TAG", "\"v1.1.9\"")
    }

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = file(releaseStoreFile!!)
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            isShrinkResources = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        buildConfig = true
    }

    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
}

dependencies {
    // Provided by LSPosed at runtime; never packaged into the module APK.
    compileOnly("io.github.libxposed:api:102.0.0")
}