import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// Runs the vectors and the whole client on a device, in the form in which apps ship the SDK:
// optimized and obfuscated by R8, with no rules for it. `scripts/device-tests.sh` starts it.
//
// It is an app and not an instrumented test, because R8 removes what an instrumented test needs
// from the app it is loaded into.
plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.ktlint)
}

android {
    namespace = "io.traffical.devicetests"
    compileSdk = libs.versions.compileSdk
        .get()
        .toInt()

    defaultConfig {
        applicationId = "io.traffical.devicetests"
        minSdk = libs.versions.minSdk
            .get()
            .toInt()
        targetSdk = compileSdk
        versionCode = 1
        versionName = "1.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_1_8
        targetCompatibility = JavaVersion.VERSION_1_8
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_1_8)
        allWarningsAsErrors.set(true)
        optIn.add("io.traffical.core.InternalTrafficalApi")
    }
}

dependencies {
    implementation(project(":traffical-android"))
    implementation(project(":spec-testkit"))
}
