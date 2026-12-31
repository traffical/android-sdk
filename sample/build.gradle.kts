import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.ktlint)
}

android {
    namespace = "io.traffical.sample"
    compileSdk = libs.versions.compileSdk
        .get()
        .toInt()

    defaultConfig {
        applicationId = "io.traffical.sample"
        minSdk = libs.versions.minSdk
            .get()
            .toInt()
        targetSdk = compileSdk
        versionCode = 1
        versionName = "1.0"

        // In ~/.gradle/gradle.properties, or with -P. Without them, the app shows the config in its assets.
        for (name in listOf("orgId", "projectId", "env", "apiKey")) {
            val value = providers.gradleProperty("traffical.sample.$name").getOrElse("")
            buildConfigField("String", name.replace(Regex("[A-Z]"), "_$0").uppercase(), "\"$value\"")
        }
    }

    buildFeatures {
        buildConfig = true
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
    }
}

dependencies {
    // In your app: implementation("io.traffical:traffical-android:<version>")
    implementation(project(":traffical-android"))
}
