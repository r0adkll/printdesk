// Slicers behind one interface (D113). Runs on any JVM, so that a server can slice as a desktop does:
// nothing here knows a Mac, a window or how a package's files are fetched.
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
  implementation(projects.shared.presets)
  implementation(projects.shared.threemf)
  implementation(libs.kotlinx.serialization.json)

  testImplementation(kotlin("test"))
}

tasks.test {
  useJUnitPlatform()
}
