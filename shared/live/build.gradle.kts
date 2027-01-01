// What the server says over its live connection, and the client that listens to it (D108). Used by
// the server, the desktop app and, later, the mobile app.
plugins {
  id("app.printdesk.multiplatform")
  alias(libs.plugins.kotlin.serialization)
}

kotlin {
  sourceSets {
    commonMain.dependencies {
      api(projects.shared.status)
      api(libs.kotlinx.coroutines.core)
      api(libs.ktor.client.core)
      implementation(libs.ktor.client.websockets)
      implementation(libs.kotlinx.serialization.json)
    }
    jvmMain.dependencies {
      implementation(libs.ktor.client.okhttp)
    }
  }
}
