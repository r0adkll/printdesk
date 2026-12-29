plugins {
  id("app.printdesk.kotlin.jvm")
  alias(libs.plugins.kotlin.serialization)
  alias(libs.plugins.sqldelight)
  application
}

sqldelight {
  databases {
    create("PrintdeskDb") {
      packageName.set("app.printdesk.server.db")
      dialect(libs.sqldelight.dialect.sqlite)
    }
  }
}

kotlin {
  compilerOptions {
    allWarningsAsErrors.set(true)
  }
}

application {
  mainClass.set("app.printdesk.server.MainKt")
  applicationName = "printdesk"
}

dependencies {
  implementation(projects.shared.model)
  implementation(projects.shared.threemf)

  implementation(libs.kotlinx.coroutines.core)
  implementation(libs.kotlinx.serialization.json)
  implementation(libs.ktor.server.core)
  implementation(libs.ktor.server.cio)
  implementation(libs.ktor.server.content.negotiation)
  implementation(libs.ktor.server.status.pages)
  implementation(libs.ktor.serialization.kotlinx.json)
  implementation(libs.ktor.server.auth)
  implementation(libs.ktor.server.sessions)
  implementation(libs.ktor.client.core)
  implementation(libs.ktor.client.cio)
  implementation(libs.sqldelight.sqlite.driver)
  implementation(libs.sqlite.jdbc)
  runtimeOnly(libs.logback.classic)

  testImplementation(kotlin("test"))
  testImplementation(libs.ktor.server.test.host)
  testImplementation(libs.ktor.client.mock)
  testImplementation(libs.kotlinx.coroutines.test)
}

tasks.test {
  useJUnitPlatform()
}
