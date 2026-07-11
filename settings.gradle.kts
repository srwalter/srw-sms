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

rootProject.name = "srw-sms"

include(
    ":app",
    ":core:model",
    ":core:common",
    ":domain",
    ":data",
    ":telephony",
    ":ui",
)
