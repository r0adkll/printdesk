package app.printdesk.engine

import app.printdesk.model.AdjustmentOutcome
import app.printdesk.model.JobPackage
import java.security.MessageDigest
import kotlinx.serialization.json.Json

// By what an earlier slice is known to be the same, or nearly (D70, D113). Alike wherever slicing is done.

/**
 * Everything the sliced result depends on, as one hash: the job file, the plate, the printer,
 * every preset with its version, what adjustments set over them, the colours and their order, and
 * the slicer itself. An adjustment that sets nothing leaves the key as it is. The server
 * gives a changed preset a new version, so tuning a preset changes the key.
 */
fun JobPackage.sliceKey(slicer: SlicerEngine): String =
  sha256(Json.encodeToString(JobPackage.serializer(), whatCounts()) + "\n" + slicer.identity)

/** This without what makes no difference to the sliced result. */
fun JobPackage.whatCounts(): JobPackage = copy(warnings = emptyList(), adjustments = adjustments.filter { it.outcome == AdjustmentOutcome.APPLIED })

/** What slices have to have in common for their weights to be worth comparing: the same parts of the same plate, and all else but the colors and the slicer's own version. See [requireWeight]. */
fun JobPackage.weighing(): String =
  sha256((listOf(jobId, printer.id, engine, process) + filaments.sortedBy { it.position }.map { it.preset } + listOfNotNull(parts?.printed)).joinToString("\n"))

fun sha256(text: String): String =
  MessageDigest.getInstance("SHA-256").digest(text.encodeToByteArray()).joinToString("") { "%02x".format(it) }
