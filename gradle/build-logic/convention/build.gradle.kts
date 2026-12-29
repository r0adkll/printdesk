plugins {
  `kotlin-dsl`
}

java {
  toolchain {
    languageVersion.set(JavaLanguageVersion.of(21))
  }
}

dependencies {
  compileOnly(libs.kotlin.gradlePlugin)
}

gradlePlugin {
  plugins {
    register("kotlinMultiplatform") {
      id = "app.printdesk.multiplatform"
      implementationClass = "app.printdesk.convention.KotlinMultiplatformConventionPlugin"
    }
    register("kotlinJvm") {
      id = "app.printdesk.kotlin.jvm"
      implementationClass = "app.printdesk.convention.KotlinJvmConventionPlugin"
    }
  }
}
