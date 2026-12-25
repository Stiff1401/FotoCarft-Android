import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Signing data stays out of the repository: signing.properties in the project folder, or the file
// named by FOTOCARFT_SIGNING (storeFile, storePassword, keyAlias, keyPassword).
val signing = Properties().apply {
    val file = System.getenv("FOTOCARFT_SIGNING")?.let(::File) ?: rootProject.file("signing.properties")
    if (file.isFile) file.inputStream().use(::load)
}

android {
    namespace = "de.fotocarft"
    compileSdk = 36
    ndkVersion = "29.0.14206865"

    defaultConfig {
        applicationId = "de.fotocarft"
        minSdk = 30
        targetSdk = 36
        versionCode = 5
        versionName = "0.4.1"
        ndk { abiFilters += "arm64-v8a" }
    }

    signingConfigs {
        if (signing.containsKey("storeFile")) {
            create("release") {
                storeFile = File(signing.getProperty("storeFile"))
                storePassword = signing.getProperty("storePassword")
                keyAlias = signing.getProperty("keyAlias")
                keyPassword = signing.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    // PhotoCraft is one very large library: compressed, the APK is less than half as big.
    packaging {
        jniLibs { useLegacyPackaging = true }
        dex { useLegacyPackaging = true }
    }
    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }
}

kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

val buildEngine by tasks.registering(Exec::class) {
    description = "Builds the Rust engine for arm64 tablets."
    workingDir = rootProject.projectDir
    commandLine("bash", "scripts/build-engine.sh")
    environment("ANDROID_NDK", android.ndkDirectory.path)
}
tasks.matching { it.name.matches(Regex("merge(Debug|Release)JniLibFolders")) }.configureEach { dependsOn(buildEngine) }

dependencies {
    // The version that `android-activity` in rust/ speaks. Its C++ part stays unused.
    implementation("androidx.games:games-activity:4.4.0")
    implementation("androidx.appcompat:appcompat:1.7.1")
    implementation("androidx.activity:activity:1.11.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.16")
}
