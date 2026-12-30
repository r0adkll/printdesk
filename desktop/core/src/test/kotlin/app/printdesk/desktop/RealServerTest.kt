package app.printdesk.desktop

import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/** Runs only when pointed at a running server: the catalog calls, over real HTTP. Adds nothing. */
class RealServerTest {
  @Test
  fun `the catalog can be browsed on a real server, when asked for`() {
    val server = System.getenv("PRINTDESK_REAL_SERVER") ?: return
    val token = System.getenv("PRINTDESK_REAL_TOKEN_FILE")?.let(::File)?.takeIf { it.isFile }?.readText()?.trim() ?: return
    val api = HttpPrintdeskApi(server, token)

    val status = if (api.catalogStatus().colors == 0) api.refreshCatalog() else api.catalogStatus()
    val types = api.catalogTypes(null)
    val bambu = api.catalogBrands("PLA").first { it.name == "Bambu Lab" }
    val lines = api.catalogLines(bambu.id, "PLA")
    val plan = api.catalogLine(lines.first { it.name == "PLA Matte" }.id)
    val found = api.catalogLines(null, null, "overture pla")

    println("REAL SERVER ${status.version}: ${status.brands} makers; types ${types.take(4).map { it.name }}; Bambu PLA lines ${lines.size}")
    println("REAL SERVER ${plan.materialName}: ${plan.colors.size} colors, ${plan.colors.count { it.colorId != null }} there; search found ${found.size}")
    assertTrue(status.colors > 10_000 && plan.colors.size > 15 && found.isNotEmpty())
  }

  /** Leaves the server as it found it: the same options and recipes are saved back, and the colorway it makes is deleted. */
  @Test
  fun `a project can be edited on a real server, when asked for`() {
    val server = System.getenv("PRINTDESK_REAL_SERVER") ?: return
    val token = System.getenv("PRINTDESK_REAL_TOKEN_FILE")?.let(::File)?.takeIf { it.isFile }?.readText()?.trim() ?: return
    val api = HttpPrintdeskApi(server, token)
    val listed = api.projects().firstOrNull() ?: return
    val project = api.project(listed.id)
    println("REAL SERVER editing ${project.name}: ${api.colors().size} colors, ${api.materials().size} materials, ${api.recipes().size} recipes, ${project.options.size} options")

    assertTrue(api.saveOptions(project.id, project.options).options == project.options)
    assertTrue(api.saveJobRecipes(project.id, project.jobRecipes).jobRecipes == project.jobRecipes)
    if (project.options.isEmpty()) return
    val choices = project.options.associate { it.name to ((it.defaultColor ?: it.defaultChoice)!!) }
    val made = api.saveColorway(project.id, null, app.printdesk.model.SaveColorway("printdesk editor check", choices))
    try {
      assertTrue(api.saveColorway(project.id, made.id, app.printdesk.model.SaveColorway("printdesk editor check 2", choices)).name.endsWith("2"))
      assertTrue(api.project(project.id).colorways.any { it.id == made.id })
    } finally {
      api.deleteColorway(project.id, made.id)
    }
    assertTrue(api.project(project.id).colorways == project.colorways)
  }
}
