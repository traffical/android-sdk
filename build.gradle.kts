plugins {
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.animalsniffer) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.ktlint) apply false
    alias(libs.plugins.binary.compatibility)
    alias(libs.plugins.dokka) apply false
    alias(libs.plugins.maven.publish) apply false
}

// Fails the build if the public API changes unnoticed. To accept a change: ./gradlew apiDump
apiValidation {
    ignoredProjects += listOf("spec-testkit", "device-tests", "sample")
    ignoredPackages += "io.traffical.core.internal"
    nonPublicMarkers += "io.traffical.core.InternalTrafficalApi"
}
