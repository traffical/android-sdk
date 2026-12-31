import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinVersion

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.animalsniffer)
    alias(libs.plugins.ktlint)
    alias(libs.plugins.dokka)
    alias(libs.plugins.maven.publish)
}

group = property("GROUP") as String
version = property("VERSION_NAME") as String

java {
    sourceCompatibility = JavaVersion.VERSION_1_8
    targetCompatibility = JavaVersion.VERSION_1_8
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

// This module is compiled against all of the Java library, but the oldest supported Android has only
// a part of it, and lint does not look into modules without Android.
animalsniffer {
    toolVersion = libs.versions.animalsniffer.tool
        .get()
    sourceSets = listOf(project.sourceSets.main.get())
}

dependencies {
    signature(variantOf(libs.android.signatures) { artifactType("signature") })

    testImplementation(project(":spec-testkit"))
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.test {
    useJUnitPlatform()
    // How much the slow tests do, and where they get more cases from. See CONTRIBUTING.md.
    for (name in listOf("traffical.fuzzIterations", "traffical.fuzzSeed", "traffical.parityCases", "traffical.patternCases")) {
        providers.gradleProperty(name).orNull?.let { systemProperty(name, it) }
    }
}
