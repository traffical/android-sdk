import kotlinx.validation.KotlinApiBuildTask
import kotlinx.validation.KotlinApiCompareTask
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinVersion
import org.jetbrains.kotlin.gradle.tasks.KotlinJvmCompile

plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.ktlint)
    alias(libs.plugins.dokka)
    alias(libs.plugins.maven.publish)
}

group = property("GROUP") as String
version = property("VERSION_NAME") as String

android {
    namespace = "io.traffical.android"
    compileSdk = libs.versions.compileSdk
        .get()
        .toInt()

    defaultConfig {
        minSdk = libs.versions.minSdk
            .get()
            .toInt()
        buildConfigField("String", "VERSION_NAME", "\"$version\"")
    }

    buildFeatures {
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_1_8
        targetCompatibility = JavaVersion.VERSION_1_8
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            all { it.maxHeapSize = "2g" }
        }
    }

    lint {
        warningsAsErrors = true
        abortOnError = true
        // The versions in the catalog are chosen on purpose, and CI has to be reproducible.
        disable += setOf("GradleDependency", "NewerVersionAvailable", "AndroidGradlePluginVersion")
    }
}

kotlin {
    explicitApi()
    coreLibrariesVersion = libs.versions.kotlin.stdlib
        .get()
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_1_8)
        languageVersion.set(
            KotlinVersion.fromVersion(
                libs.versions.kotlin.api
                    .get(),
            ),
        )
        apiVersion.set(
            KotlinVersion.fromVersion(
                libs.versions.kotlin.api
                    .get(),
            ),
        )
        allWarningsAsErrors.set(true)
        // A null from Java must reach the code that contains errors, and not throw on the way in.
        freeCompilerArgs.add("-Xno-param-assertions")
        optIn.add("io.traffical.core.InternalTrafficalApi")
    }
}

// The plugin that validates the API does not find this module, because here it is the Android plugin
// that compiles Kotlin. So its tasks are set up by hand, with the names they have elsewhere.
val apiValidation = configurations.create("apiValidation")
val apiFile = layout.projectDirectory.file("api/traffical-android.api")
val apiBuild = tasks.register<KotlinApiBuildTask>("apiBuild") {
    inputClassesDirs.from(provider { tasks.named<KotlinJvmCompile>("compileReleaseKotlin").flatMap { it.destinationDirectory } })
    outputApiFile.set(layout.buildDirectory.file("api/traffical-android.api"))
    runtimeClasspath.from(apiValidation)
}
val apiCheck = tasks.register<KotlinApiCompareTask>("apiCheck") {
    projectApiFile.set(apiFile)
    generatedApiFile.set(apiBuild.flatMap { it.outputApiFile })
    mustRunAfter("apiDump")
}
tasks.register<Copy>("apiDump") {
    from(apiBuild)
    into(apiFile.asFile.parentFile)
}
tasks.check { dependsOn(apiCheck) }

dependencies {
    apiValidation(libs.asm.tree)
    apiValidation(libs.kotlin.metadata)

    api(project(":traffical-core"))
    api(libs.kotlinx.coroutines.core)

    testImplementation(project(":spec-testkit"))
    testImplementation(libs.junit4)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
}
