import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinVersion

// Test-only and never published. Runs the shared sdk-spec vectors against any implementation of
// `SpecSubject`, so the engine, the Android client and the on-device tests all use one harness.
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.ktlint)
}

java {
    sourceCompatibility = JavaVersion.VERSION_1_8
    targetCompatibility = JavaVersion.VERSION_1_8
}

kotlin {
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
        optIn.add("io.traffical.core.InternalTrafficalApi")
    }
}

dependencies {
    api(project(":traffical-core"))
}

/** Packs the fixtures as resources, plus an index: a classpath on a device cannot be listed. */
abstract class PackSpec : DefaultTask() {
    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val specDirectory: DirectoryProperty

    @get:OutputDirectory
    abstract val outputDirectory: DirectoryProperty

    @TaskAction
    fun pack() {
        val spec = specDirectory.get().asFile
        val fixtures = spec
            .resolve("test-vectors/fixtures")
            .listFiles()
            .orEmpty()
            .filter { it.isFile }
            .sortedBy { it.name }
        check(fixtures.isNotEmpty()) {
            "No sdk-spec fixtures found. Run: git submodule update --init"
        }
        val target = outputDirectory.get().asFile.resolve("traffical-spec")
        target.deleteRecursively()
        target.mkdirs()
        fixtures.forEach { it.copyTo(target.resolve(it.name)) }
        spec.resolve("schemas/events.schema.json").copyTo(target.resolve("events.schema.json"))
        target.resolve("index.txt").writeText(fixtures.joinToString("\n") { it.name })
    }
}

val packSpec = tasks.register<PackSpec>("packSpec") {
    specDirectory.set(rootProject.layout.projectDirectory.dir("sdk-spec"))
    outputDirectory.set(layout.buildDirectory.dir("generated/spec"))
}

sourceSets.main {
    resources.srcDir(packSpec)
}
