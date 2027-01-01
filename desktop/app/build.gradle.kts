import org.jetbrains.compose.desktop.application.dsl.TargetFormat

// The desktop app's window: its own design system on Compose Foundation (D59), screens on Circuit,
// wiring by Metro (D39). What it does behind the window lives in :desktop:core.
plugins {
  id("app.printdesk.kotlin.jvm")
  alias(libs.plugins.compose)
  alias(libs.plugins.compose.compiler)
  alias(libs.plugins.metro)
  alias(libs.plugins.kotlin.serialization)
}

kotlin {
  compilerOptions {
    allWarningsAsErrors.set(true)
  }
}

dependencies {
  implementation(projects.desktop.core)
  implementation(projects.shared.live)
  // Only to call the Mac's own notification centre (D110).
  implementation(libs.jna)
  implementation(libs.compose.desktop)
  implementation(libs.compose.foundation)
  implementation(libs.compose.unstyled)
  implementation(libs.circuit.foundation)
  implementation(libs.kotlinx.coroutines.swing)
  implementation(libs.kotlinx.serialization.json)

  testImplementation(kotlin("test"))
  testImplementation(libs.compose.ui.test)
  testImplementation(libs.kotlinx.coroutines.test)
}

tasks.test {
  useJUnitPlatform()
  // Screens are drawn off-screen; no display is needed.
  systemProperty("java.awt.headless", "true")
  systemProperty("printdesk.shots", layout.buildDirectory.dir("screens").get().asFile.path)
}

compose.desktop {
  application {
    mainClass = "app.printdesk.desktop.app.MainKt"
    nativeDistributions {
      targetFormats(TargetFormat.Dmg)
      packageName = "Printdesk"
      packageVersion = "1.0.0"
      // The packaged runtime holds only the Java modules named here. java.net.http is the server
      // client; without it the app starts but cannot connect.
      modules("java.instrument", "java.net.http", "jdk.unsupported")
      // Not signed unless the building Mac's own Gradle properties ask for it: docs/DEPLOY.md.
      macOS {
        bundleID = "app.printdesk.desktop"
        appCategory = "public.app-category.utilities"
        // The oldest macOS there is for Apple silicon, and what the bundled Java and Skia are built for.
        minimumSystemVersion = "11.0"
        iconFile.set(project.file("icons/printdesk.icns"))
      }
    }
  }
}
