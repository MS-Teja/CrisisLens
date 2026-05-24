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
        // LiteRT-LM community repository or snapshot might be required depending on availability, 
        // but typically mavenCentral() or google() covers it. We'll add this just in case:
        maven { url = uri("https://oss.sonatype.org/content/repositories/snapshots") }
    }
}
rootProject.name = "CrisisLens"
include(":app")
