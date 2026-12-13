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
rootProject.name = "Jarvis"
include(":app")

// Official llama.cpp Android inference library (pinned Git submodule).
include(":llama-android")
project(":llama-android").projectDir = file("app/src/main/cpp/llama.cpp/examples/llama.android/lib")
