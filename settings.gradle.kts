pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
    }
}

dependencyResolutionManagement {
    repositoriesMode = RepositoriesMode.FAIL_ON_PROJECT_REPOS
    repositories {
        mavenCentral()
    }
}

rootProject.name = "masroof-api"

// core:    the engine. Plain Kotlin, no HTTP, no database.
// service: the Ktor application (HTTP, PostgreSQL, files, jobs, demo).
// devdb:   a PostgreSQL for this computer and for the tests. Never part of the application.
include("core", "service", "devdb")
