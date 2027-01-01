// What the desktop app does that has nothing to do with its windows: talk to the server, run the
// slicer, hand a sliced file to a printer. The command-line tool uses it too.
plugins {
  id("app.printdesk.kotlin.jvm")
  alias(libs.plugins.kotlin.serialization)
}

kotlin {
  compilerOptions {
    allWarningsAsErrors.set(true)
  }
}

dependencies {
  api(projects.shared.model)
  api(projects.shared.presets)
  api(projects.shared.engine)
  api(projects.shared.status)
  implementation(libs.kotlinx.serialization.json)

  testImplementation(kotlin("test"))
}

tasks.test {
  useJUnitPlatform()
}
