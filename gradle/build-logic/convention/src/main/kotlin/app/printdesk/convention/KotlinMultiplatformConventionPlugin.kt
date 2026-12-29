package app.printdesk.convention

import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.configure
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension

/**
 * Shared modules are Kotlin Multiplatform from the start (D24). The iOS targets are declared so
 * that `commonMain` cannot quietly pick up JVM-only APIs; Android joins when the mobile app does.
 */
class KotlinMultiplatformConventionPlugin : Plugin<Project> {
  override fun apply(target: Project) = with(target) {
    pluginManager.apply("org.jetbrains.kotlin.multiplatform")

    extensions.configure<KotlinMultiplatformExtension> {
      compilerOptions {
        allWarningsAsErrors.set(true)
        freeCompilerArgs.add("-Xexpect-actual-classes")
      }

      applyDefaultHierarchyTemplate()

      jvm()
      iosArm64()
      iosSimulatorArm64()

      sourceSets.commonTest.dependencies {
        implementation(kotlin("test"))
      }
    }

    configureJava()
  }
}
