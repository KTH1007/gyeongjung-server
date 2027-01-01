pluginManagement {
    includeBuild("build-logic")
}

dependencyResolutionManagement {
    repositories {
        mavenCentral()
    }
}

rootProject.name = "gyeongjung-server"

include("shared", "ops", "station", "schedule", "collector", "passage", "status", "app")
