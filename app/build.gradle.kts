import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Der Signaturschlüssel liegt bewusst außerhalb des Projekts. Ohne ihn entsteht eine unsignierte Release-APK.
val signingDir = File(System.getProperty("user.home"), ".android/reader-app")
val signing = File(signingDir, "signing.properties").takeIf { it.exists() }
    ?.let { file -> Properties().apply { file.inputStream().use(::load) } }

android {
    namespace = "io.github.lbruegg.pivotword"
    compileSdk = 35
    defaultConfig {
        applicationId = "io.github.lbruegg.pivotword"
        minSdk = 23
        targetSdk = 35
        versionCode = 11
        versionName = "1.10"
    }
    signingConfigs {
        if (signing != null) create("release") {
            storeFile = File(signingDir, "release.jks")
            storePassword = signing.getProperty("storePassword")
            keyAlias = signing.getProperty("keyAlias")
            keyPassword = signing.getProperty("storePassword")
        }
    }
    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            // Mit hinterlegtem Schlüssel nutzt auch der Fork-Build immer dasselbe Zertifikat,
            // damit eine neue Fassung über die installierte gelegt werden kann.
            if (signing != null) signingConfig = signingConfigs.getByName("release")
        }
        release { signingConfig = signingConfigs.findByName("release") }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies { testImplementation("junit:junit:4.13.2") }
