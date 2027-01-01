import java.util.Properties

plugins {
    id("com.android.application")
}

val appVersion = providers.gradleProperty("fontube.version").get()

// Not in the repository: without it the release build is not signed.
val signing = Properties().apply { rootProject.file("keystore.properties").takeIf { it.exists() }?.inputStream()?.use(::load) }

android {
    namespace = "app.fontube"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        // Android knows an installed app by this id: a new one would lose the sign-in, the saved videos and the updates
        applicationId = "app.phonetube"
        minSdk = 26
        targetSdk = 37
        versionName = appVersion
        buildConfigField("String", "NETWORK_SETS", groovy.json.JsonOutput.toJson(rootProject.file("../network-sets.json").readText()))
        // 0.1.0 -> 100, 1.2.3 -> 10203
        versionCode = appVersion.split(".").fold(0) { n, part -> n * 100 + part.toInt() }
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64") }
    }
    ndkVersion = "29.0.14206865"
    externalNativeBuild { cmake { path = file("src/main/cpp/CMakeLists.txt"); version = "3.31.6" } }
    // As files: the program among them is started, see HardNetwork.kt
    packaging { jniLibs { useLegacyPackaging = true } }
    signingConfigs {
        if (signing.isNotEmpty()) create("release") {
            storeFile = rootProject.file(signing.getProperty("file"))
            storePassword = signing.getProperty("password")
            keyAlias = "youdesk"
            keyPassword = signing.getProperty("password")
        }
    }
    buildTypes {
        // Stands beside the real app
        debug { applicationIdSuffix = ".debug" }
        release { signingConfig = signingConfigs.findByName("release") }
    }
    buildFeatures { buildConfig = true }
    // The pages, built by `pnpm run pack:android`
    sourceSets["main"].assets.srcDir(rootProject.file("../dist/android"))
}

dependencies {
    implementation("androidx.webkit:webkit:1.18.0")
}
