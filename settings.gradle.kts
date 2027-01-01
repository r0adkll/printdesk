pluginManagement {
  includeBuild("gradle/build-logic")
  repositories {
    google()
    gradlePluginPortal()
    mavenCentral()
  }
}

dependencyResolutionManagement {
  repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
  repositories {
    google()
    mavenCentral()
  }
}

enableFeaturePreview("TYPESAFE_PROJECT_ACCESSORS")

rootProject.name = "printdesk"

include(
  ":shared:model",
  ":shared:threemf",
  ":shared:presets",
  ":shared:engine",
  ":shared:status",
  ":shared:live",
  ":server",
  ":desktop:core",
  ":desktop:app",
  ":cli",
)
