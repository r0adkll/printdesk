plugins {
  id("app.printdesk.kotlin.jvm")
  application
}

kotlin {
  compilerOptions {
    allWarningsAsErrors.set(true)
  }
}

application {
  mainClass.set("app.printdesk.cli.MainKt")
  applicationName = "printdesk-cli"
}

dependencies {
  implementation(projects.shared.model)
  implementation(projects.shared.presets)
  implementation(projects.desktop.core)
  implementation(libs.kotlinx.serialization.json)

  testImplementation(kotlin("test"))
}

tasks.test {
  useJUnitPlatform()
}
