package app.printdesk.server

import app.printdesk.model.CornerSpot
import app.printdesk.model.FlatPoint
import app.printdesk.model.Job
import app.printdesk.model.JobObject
import app.printdesk.model.JobPart
import app.printdesk.model.JobSeam
import app.printdesk.model.ObjectShape
import app.printdesk.model.Project
import app.printdesk.model.SaveJobSeam
import app.printdesk.model.SeamCorner
import app.printdesk.server.db.PrintdeskDb
import app.printdesk.threemf.Footprint
import app.printdesk.threemf.Footprints
import app.printdesk.threemf.ObjectCorner
import app.printdesk.threemf.SeamPaint
import app.printdesk.threemf.ThreeMfArchive
import app.printdesk.threemf.ZipIo
import kotlin.math.roundToLong
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import org.slf4j.LoggerFactory

/** The corner each object's seam is hidden at, and the outlines it is chosen on (D103). */
class Seams(private val db: PrintdeskDb, private val files: FileStore) {
  private val shapeMap = MapSerializer(String.serializer(), ObjectShape.serializer())
  private val log = LoggerFactory.getLogger(Seams::class.java)

  fun of(projectId: String): List<JobSeam> = db.seamsQueries.seamsOf(projectId).executeAsList()
    .map { JobSeam(it.job_name, it.object_name, it.occurrence.toInt(), SeamCorner.valueOf(it.corner)) }

  /** Chooses or clears one object's corner. A choice the latest version has no object for any more can still be cleared. */
  fun save(project: Project, request: SaveJobSeam) {
    val corner = request.corner
    val stored = of(project.id).any { it.job == request.job && it.objectName == request.objectName && it.occurrence == request.occurrence }
    if (corner != null || !stored) {
      val job = project.versions.last().jobs.firstOrNull { it.name == request.job } ?: throw InvalidException("this project has no plate named '${request.job}'")
      if (job.objects.none { it.name == request.objectName && it.occurrence == request.occurrence }) {
        val which = if (request.occurrence == 1) "" else " number ${request.occurrence}"
        throw InvalidException("plate '${job.name}' has no object$which named '${request.objectName}'")
      }
    }
    if (corner == null) {
      db.seamsQueries.clearSeam(project.id, request.job, request.objectName, request.occurrence.toLong())
    } else {
      db.seamsQueries.saveSeam(project.id, request.job, request.objectName, request.occurrence.toLong(), corner.name)
    }
  }

  /** The objects [parts] make up, with the outline of each when the template to look in is given. */
  fun objects(templateFile: String?, parts: List<JobPart>): List<JobObject> {
    val shapes = templateFile?.let(::shapes).orEmpty()
    val seen = HashMap<String, Int>()
    return parts.distinctBy { it.objectId }.map { part ->
      val occurrence = (seen[part.objectName] ?: 0) + 1
      seen[part.objectName] = occurrence
      JobObject(part.objectId, part.objectName, occurrence, shapes[part.objectId])
    }
  }

  /** Every object of a template from above, by object id. Worked out when first asked for, and kept. */
  private fun shapes(templateFile: String): Map<String, ObjectShape> {
    db.seamsQueries.shapesOf(templateFile).executeAsOneOrNull()?.let { return Json.decodeFromString(shapeMap, it) }
    val bytes = files.get(templateFile) ?: return emptyMap()
    val shapes = try {
      val archive = ZipIo.read(bytes)
      Footprints.read(archive, null).mapValues { it.value.toShape() }
    } catch (e: Exception) {
      // A project whose geometry cannot be read is still a project; its objects just have no outline.
      log.warn("The outlines of template {} could not be worked out: {}", templateFile, e.message)
      emptyMap()
    }
    db.seamsQueries.saveShapes(templateFile, Json.encodeToString(shapeMap, shapes))
    return shapes
  }

  private fun Footprint.toShape() = ObjectShape(
    outline = outline.toList().chunked(2) { (x, y) -> FlatPoint(x.hundredths(), y.hundredths()) },
    corners = SeamCorner.entries.map { corner -> tips.getValue(corner.onObject()).let { (x, y) -> CornerSpot(corner, FlatPoint(x.hundredths(), y.hundredths())) } },
    low = low.map { it.hundredths() },
    high = high.map { it.hundredths() },
    placement = placement.map { it.toDouble() },
    upright = upright,
  )

  private fun Float.hundredths() = (this * 100.0).roundToLong() / 100.0

  /** Paints the corners chosen for [job]'s objects into its job file. Also answers what could not be done, for a person. */
  fun paint(archive: ThreeMfArchive, project: Project, job: Job): Pair<ThreeMfArchive, List<String>> {
    val chosen = project.seams.filter { it.job == job.name }
    val corners = job.objects.mapNotNull { obj -> chosen.firstOrNull { it.objectName == obj.name && it.occurrence == obj.occurrence }?.let { obj to it.corner.onObject() } }
    if (corners.isEmpty()) return archive to emptyList()
    val result = SeamPaint.paint(archive, corners.associate { (obj, corner) -> obj.objectId to corner }, printed = job.objects.map { it.objectId }.toSet())
    return result.archive to corners.mapNotNull { (obj, _) ->
      val why = when (val outcome = result.outcomes.getValue(obj.objectId)) {
        is SeamPaint.Outcome.Painted -> return@mapNotNull null
        SeamPaint.Outcome.NothingThere -> "no surface there faces out of the corner"
        is SeamPaint.Outcome.Refused -> outcome.why
      }
      "The seam of ${obj.name} was not moved to the chosen corner: $why."
    }
  }

  private fun SeamCorner.onObject() = when (this) {
    SeamCorner.LOW_X_LOW_Y -> ObjectCorner.LOW_X_LOW_Y
    SeamCorner.HIGH_X_LOW_Y -> ObjectCorner.HIGH_X_LOW_Y
    SeamCorner.LOW_X_HIGH_Y -> ObjectCorner.LOW_X_HIGH_Y
    SeamCorner.HIGH_X_HIGH_Y -> ObjectCorner.HIGH_X_HIGH_Y
  }
}
