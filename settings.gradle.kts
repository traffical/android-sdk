pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "traffical-android-sdk"

include(":spec-testkit")
include(":traffical-core")
include(":traffical-android")
include(":device-tests")
include(":sample")
