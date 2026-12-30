package app.printdesk.desktop

import java.io.File

/** How much room earlier slices take: how many job folders, and their size. */
data class SliceUsage(val folders: Int, val bytes: Long)

// A job's folder is named by its file's hash and its printer (see Dispatcher); nothing else under the work folder is touched.
private val SLICE_FOLDER = Regex("[0-9a-f]{16}-.{1,8}")

private fun old(workRoot: File, keep: Collection<File>): List<File> {
  val kept = keep.mapNotNull { it.parentFile?.absoluteFile }.toSet()
  return workRoot.listFiles().orEmpty().filter { it.isDirectory && SLICE_FOLDER.matches(it.name) && it.absoluteFile !in kept }
}

/** The earlier slices under [workRoot], leaving out the folders of the files in [keep]. */
fun sliceUsage(workRoot: File, keep: Collection<File> = emptyList()): SliceUsage =
  old(workRoot, keep).let { folders -> SliceUsage(folders.size, folders.sumOf { folder -> folder.walkBottomUp().filter { it.isFile }.sumOf { it.length() } }) }

/** Deletes the earlier slices under [workRoot], except the folders of the files in [keep]. Answers what went. */
fun clearSlices(workRoot: File, keep: Collection<File> = emptyList()): SliceUsage {
  val gone = sliceUsage(workRoot, keep)
  old(workRoot, keep).forEach { it.deleteRecursively() }
  return gone
}
