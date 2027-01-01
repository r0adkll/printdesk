package app.printdesk.desktop

import app.printdesk.model.Job
import app.printdesk.model.JobObject
import app.printdesk.model.JobSeam
import app.printdesk.model.MeshPart
import app.printdesk.model.SeamCorner

/** The corner chosen for [obj] of [job], if one was. */
fun List<JobSeam>.cornerOf(job: String, obj: JobObject): SeamCorner? = firstOrNull { it.job == job && it.objectName == obj.name && it.occurrence == obj.occurrence }?.corner

/** What the marks of [seamMarks] give as their slot, which is none of the project's. */
const val SEAM_MARK = "seam corner"

/** A thin post standing at each corner chosen for a seam, where the job's geometry has the object on its plate (D103). */
fun seamMarks(job: Job, seams: List<JobSeam>): List<MeshPart> = job.objects.mapNotNull { obj ->
  val shape = obj.shape?.takeIf { it.upright } ?: return@mapNotNull null
  val corner = seams.cornerOf(job.name, obj) ?: return@mapNotNull null
  val at = shape.corners.first { it.corner == corner }.at
  // Just outside the surface, and a little taller than the object, so that it is seen from most sides.
  val x = at.x + corner.x * POST_MM; val y = at.y + corner.y * POST_MM
  val points = listOf(shape.low[2] - POST_MM, shape.high[2] + POST_MM).flatMap { z ->
    listOf(-1 to -1, 1 to -1, 1 to 1, -1 to 1).flatMap { (dx, dy) -> shape.onPlate(x + dx * POST_MM, y + dy * POST_MM, z) }
  }
  MeshPart(SEAM_MARK, FloatArray(points.size) { points[it].toFloat() }, intArrayOf(0, 2, 1, 0, 3, 2, 4, 5, 6, 4, 6, 7, 0, 1, 5, 0, 5, 4, 1, 2, 6, 1, 6, 5, 2, 3, 7, 2, 7, 6, 3, 0, 4, 3, 4, 7))
}

/** Half the post's width. */
private const val POST_MM = 0.8
