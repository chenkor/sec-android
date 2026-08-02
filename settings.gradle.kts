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
        // Embedded Tor binaries (Guardian Project)
        maven {
            url = uri("https://raw.githubusercontent.com/guardianproject/gpmaven/master")
        }
    }
}
rootProject.name = "SEC"
include(":app")
