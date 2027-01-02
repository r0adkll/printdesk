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
  implementation(projects.shared.engine)
  implementation(projects.shared.model)
  implementation(projects.shared.status)
  implementation(projects.shared.live)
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
  implementation(libs.ktor.server.websockets)
  implementation(libs.ktor.client.core)
  implementation(libs.ktor.client.cio)
  implementation(libs.sqldelight.sqlite.driver)
  implementation(libs.sqlite.jdbc)
  implementation(libs.hivemq.mqtt.client)
  runtimeOnly(libs.logback.classic)

  testImplementation(kotlin("test"))
  testImplementation(libs.ktor.server.test.host)
  testImplementation(libs.ktor.client.mock)
  testImplementation(libs.kotlinx.coroutines.test)
  testImplementation(libs.logback.classic)
}

// The built web app (web/dist) is served from classpath:/web. Build it with `npm run build` in web/;
// the Dockerfile does this in its own stage. Without it there is no page, and the API still works.
tasks.processResources {
  from(rootProject.file("web/dist")) { into("web") }
}

tasks.test {
  useJUnitPlatform()
}

// How `web/e2e/serve.mjs` starts the server with simulated machines and cameras, which is among the tests.
abstract class ClasspathFile : DefaultTask() {
  @get:Classpath abstract val classpath: ConfigurableFileCollection
  @get:OutputFile abstract val file: RegularFileProperty

  @TaskAction
  fun write() = file.get().asFile.writeText(classpath.asPath)
}

tasks.register<ClasspathFile>("simulation") {
  classpath.from(sourceSets.test.get().runtimeClasspath)
  file.set(layout.buildDirectory.file("simulation/classpath.txt"))
}
