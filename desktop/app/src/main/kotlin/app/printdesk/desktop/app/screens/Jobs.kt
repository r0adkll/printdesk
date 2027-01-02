package app.printdesk.desktop.app.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.printdesk.desktop.SliceUsage
import app.printdesk.desktop.app.Command
import app.printdesk.desktop.app.Divider
import app.printdesk.desktop.app.KeepJobsFresh
import app.printdesk.desktop.app.NewJobSeed
import app.printdesk.desktop.app.Services
import app.printdesk.desktop.app.Toolbar
import app.printdesk.desktop.app.ui.Button
import app.printdesk.desktop.app.ui.Card
import app.printdesk.desktop.app.ui.Field
import app.printdesk.desktop.app.ui.Ink
import app.printdesk.desktop.app.ui.Notice
import app.printdesk.desktop.app.ui.Select
import app.printdesk.desktop.app.ui.Space
import app.printdesk.desktop.app.ui.Text
import app.printdesk.desktop.app.ui.Tone
import app.printdesk.desktop.app.ui.Type
import app.printdesk.desktop.app.waitsForYou
import app.printdesk.model.JobPrint
import app.printdesk.model.PrintJob
import app.printdesk.model.PrintStatus
import app.printdesk.model.nameOf
import com.slack.circuit.runtime.CircuitUiState
import com.slack.circuit.runtime.Navigator
import com.slack.circuit.runtime.presenter.Presenter
import com.slack.circuit.runtime.screen.Screen
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Every job on the server, by what is next for it (D107). */
data object JobsScreen : Screen {
  /** The jobs are the app's, which every screen shows, so they are read from [services]. */
  data class State(
    val services: Services,
    val old: SliceUsage,
    /** What clearing the old slices came to. */
    val note: String?,
    val clearOld: () -> Unit,
    val open: (PrintJob) -> Unit,
  ) : CircuitUiState
}

class JobsPresenter(private val navigator: Navigator, private val services: Services) : Presenter<JobsScreen.State> {
  @Composable
  override fun present(): JobsScreen.State {
    var asked by remember { mutableIntStateOf(0) }
    var old by remember { mutableStateOf(SliceUsage(0, 0)) }
    var note by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    KeepJobsFresh(services, asked, finished = true)
    KeepMachinesRead(services, asked)
    // What counts as old follows from which jobs are still going.
    LaunchedEffect(services.jobs.loaded, services.jobs.active.map { it.id }, note) { old = services.jobs.oldFiles() }
    LaunchedEffect(Unit) {
      services.commands.collect { command ->
        when (command) {
          Command.Reload -> asked++
          else -> navigator.answer(command, services)
        }
      }
    }
    return JobsScreen.State(
      services, old, note,
      clearOld = {
        scope.launch {
          note = try {
            val gone = services.jobs.clearOldFiles()
            "Cleared ${count(gone.folders, "old slice")}, ${megabytes(gone.bytes)}."
          } catch (e: CancellationException) {
            throw e
          } catch (e: Exception) {
            "Nothing was cleared: ${e.message ?: "the server did not answer"}"
          }
        }
      },
      open = { navigator.goTo(JobScreen(it.id)) },
    )
  }
}

/** What the menu asks for that is the same on the Jobs screen and a job's page. */
internal suspend fun Navigator.answer(command: Command, services: Services) {
  when (command) {
    Command.Back -> if (peek() == JobsScreen) resetRoot(ProjectsScreen) else pop()
    Command.Presets -> resetRoot(PresetsScreen)
    Command.Machines -> resetRoot(MachinesScreen)
    Command.Primary -> services.chrome.act()
    Command.Disconnect -> {
      services.disconnect()
      resetRoot(ConnectScreen)
    }
    Command.Reload, Command.MoveProjectUp, Command.MoveProjectDown -> Unit
  }
}

/** Finds out which machines there are when a screen with jobs opens, and has those read that the server does not tell of; all of them again when [asked] goes up. */
@Composable
internal fun KeepMachinesRead(services: Services, asked: Int) {
  var answered by remember { mutableIntStateOf(0) }
  LaunchedEffect(services.session, asked, services.live.isUp, services.live.machines) {
    val again = asked > answered
    answered = asked
    services.learnMachines()
    services.watch.read(services.watch.printers.map { it.id }, again)
  }
}

private fun megabytes(bytes: Long) = if (bytes < 1_000_000) "${(bytes + 999) / 1000} KB" else "%.1f MB".format(java.util.Locale.ROOT, bytes / 1_000_000.0)

/** What a print goes to, for the filter: its machine, or its printer when it has none. */
private val JobPrint.place get() = machineId ?: printerId

private enum class Group(val title: String) { Waiting("WAITING FOR YOU"), Machines("ON THE MACHINES"), Slicing("SLICING") }

private val PrintJob.group get() = if (status.waitsForYou) Group.Waiting else if (status == PrintStatus.SLICING) Group.Slicing else Group.Machines

private fun PrintJob.isFoundBy(query: String): Boolean {
  val words = query.trim()
  return words.isEmpty() || (listOfNotNull(name, orderRef, code) + prints.map { it.code }).any { words in it.lowercase() }
}

@Composable
fun JobsUi(state: JobsScreen.State, modifier: Modifier = Modifier) {
  val services = state.services
  val jobs = services.jobs
  // Kept with the screen, so that coming back from a job finds it as it was left.
  var done by rememberSaveable { mutableStateOf(false) }
  var project by rememberSaveable { mutableStateOf<String?>(null) }
  var place by rememberSaveable { mutableStateOf<String?>(null) }
  var query by rememberSaveable { mutableStateOf("") }
  var open by rememberSaveable { mutableStateOf(listOf<String>()) }
  Toolbar("Jobs", note = machinesNote(services), action = "New job", onAction = { services.newJob = NewJobSeed(null) })

  val active = jobs.active
  val finished = jobs.finished
  val all = active + finished
  val found = (if (done) finished else active).filter { job -> (project == null || job.projectId == project) && (place == null || job.prints.any { it.place == place }) && job.isFoundBy(query.lowercase()) }
  Column(modifier.fillMaxSize()) {
    Row(Modifier.fillMaxWidth().padding(horizontal = Space.l, vertical = Space.s), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
      Segments(listOf(false to "Active ${active.size}", true to if (jobs.finishedLoaded) "Done ${finished.size}" else "Done"), done) { done = it }
      Select("Project", listOf<Pair<String?, String>>(null to "All projects") + all.map { it.projectId to it.projectName }.distinctBy { it.first }, project, { project = it }, labelled = false)
      Select("Machine", listOf<Pair<String?, String>>(null to "All machines") + all.flatMap { it.prints }.map { it.place to (it.machineName ?: it.printerName) }.distinctBy { it.first }.sortedBy { it.second }, place, { place = it }, labelled = false)
      Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) { Field("", query, { query = it }, Modifier.widthIn(max = 260.dp), placeholder = "Find by name, order or code", description = "Find a job") }
    }
    Divider()
    BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
      val wide = maxWidth >= 1000.dp
      Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(Space.l), verticalArrangement = Arrangement.spacedBy(Space.l)) {
        JobProblems(services)
        if (found.isEmpty()) {
          Text(
            when {
              !jobs.loaded || (done && !jobs.finishedLoaded) -> if (jobs.unread == null) "Loading…" else ""
              (if (done) finished else active).isNotEmpty() -> "No job matches."
              done -> "No job is done yet."
              else -> "No jobs. Make one with New job, here or on a project's page."
            },
            style = Type.muted,
          )
        }
        val groups = if (done) listOf("DONE" to found) else Group.entries.map { group -> group.title to found.filter { it.group == group } }
        for ((title, members) in groups) {
          if (members.isEmpty()) continue
          Column(verticalArrangement = Arrangement.spacedBy(Space.s)) {
            Text("$title · ${members.size}", style = Type.label)
            Card(Modifier.fillMaxWidth()) {
              members.forEachIndexed { at, job ->
                if (at > 0) Divider()
                val expanded = job.id in open
                JobRow(services, job, wide, expanded, onExpand = { open = if (expanded) open - job.id else open + job.id }, onOpen = { state.open(job) })
                if (expanded) for (print in job.prints) {
                  Divider()
                  PrintRow(services, job, print, wide)
                }
              }
            }
          }
        }
      }
    }
    Divider()
    Row(Modifier.fillMaxWidth().background(Ink.sunken).padding(horizontal = Space.l, vertical = Space.s), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
      Text("${count(active.size, "active job")} · ${count(active.sumOf { it.prints.size }, "print")}", Modifier.weight(1f), style = Type.muted, maxLines = 1)
      Text(state.note ?: if (state.old.folders == 0) "No old slices on disk" else "${count(state.old.folders, "old slice")} on disk, ${megabytes(state.old.bytes)}", style = Type.muted, maxLines = 1)
      Button("Clear old slices", state.clearOld, enabled = state.old.folders > 0)
    }
  }
}

/** How old what is said of the machines is, for the toolbar. */
internal fun machinesNote(services: Services): String? = services.watch.age()

/** Why the jobs could not be read, and why the last thing asked of one was not done. */
@Composable
internal fun JobProblems(services: Services, modifier: Modifier = Modifier) {
  val jobs = services.jobs
  jobs.unread?.let { Notice(listOf(it), Tone.Bad, modifier) }
  jobs.refusal?.let { why ->
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
      Notice(listOf(why), Tone.Bad, Modifier.weight(1f))
      Button("Dismiss", { jobs.refusal = null })
    }
  }
}

@Composable
private fun JobRow(services: Services, job: PrintJob, wide: Boolean, expanded: Boolean, onExpand: () -> Unit, onOpen: () -> Unit) {
  Row(
    Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onOpen).semantics { contentDescription = "Open job ${job.name}" }.padding(start = Space.s, end = Space.m, top = 10.dp, bottom = 10.dp),
    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m),
  ) {
    Box(
      Modifier.size(28.dp).clip(RoundedCornerShape(6.dp)).clickable(role = Role.Button, onClick = onExpand).semantics { contentDescription = "${if (expanded) "Hide" else "Show"} the prints of ${job.name}" },
      contentAlignment = Alignment.Center,
    ) { Text(if (expanded) "▾" else "▸", style = Type.toolbar) }
    JobName(job, Modifier.weight(1.5f))
    Swatches(job.slots, Modifier.width(44.dp))
    TwoLines(job.platesLine(), count(job.prints.size, "print"), Modifier.weight(1.1f))
    Text(job.machinesLine(), Modifier.weight(0.8f), style = Type.muted, maxLines = 2)
    JobStatus(job, Modifier.weight(1.3f))
    if (wide) job.totals().let { totals -> TwoLines(totals?.let { duration(it.first) } ?: "–", totals?.let { grams(it.second) }.orEmpty(), Modifier.width(76.dp), mono = true) }
    Text(ago(job.createdAtEpochMillis, services.now()), Modifier.width(76.dp), style = Type.muted.copy(textAlign = TextAlign.End), maxLines = 1)
  }
}

@Composable
private fun PrintRow(services: Services, job: PrintJob, print: JobPrint, wide: Boolean) {
  Row(
    Modifier.fillMaxWidth().background(Ink.sunken).padding(start = 48.dp, end = Space.m, top = Space.s, bottom = Space.s),
    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m),
  ) {
    val width = Modifier.width(if (job.quantity > 1 || print.parts != null) 150.dp else 100.dp)
    if (print.parts == null) Text(job.nameOf(print), width, style = Type.heading, maxLines = 1)
    else Column(width, verticalArrangement = Arrangement.spacedBy(2.dp)) {
      Text(print.copy(parts = null).nameOf(job.quantity), style = Type.heading, maxLines = 1)
      Text(print.parts!!.words, style = Type.label, maxLines = 2)
    }
    PrintMachine(services, job, print, Modifier.width(if (wide) 200.dp else 170.dp), change = false)
    Box(Modifier.width(128.dp)) { StatusPill(print.status, print.progress, print.code, sending = services.jobs.isServerSending(print)) }
    PrintNote(services, job, print, Modifier.weight(1f))
    if (wide) print.slice?.let { Text("${duration(it.seconds)} · ${grams(it.grams)}", style = Type.mono.copy(color = Ink.muted), maxLines = 1) }
    PrintActions(services, job, print)
  }
}
