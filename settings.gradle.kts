pluginManagement {
    includeBuild("build-logic")
}

dependencyResolutionManagement {
    repositories {
        mavenCentral()
    }
}

rootProject.name = "gyeongjung-server"

include("shared", "ops", "station", "collector", "status", "app")
