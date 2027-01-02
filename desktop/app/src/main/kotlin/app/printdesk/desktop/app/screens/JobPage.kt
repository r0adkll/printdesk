package app.printdesk.desktop.app.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.printdesk.desktop.app.Command
import app.printdesk.desktop.app.Divider
import app.printdesk.desktop.app.KeepJobsFresh
import app.printdesk.desktop.app.NewJobForm
import app.printdesk.desktop.app.NewJobSeed
import app.printdesk.desktop.app.Rename
import app.printdesk.desktop.app.Services
import app.printdesk.desktop.app.Toolbar
import app.printdesk.desktop.app.ui.Button
import app.printdesk.desktop.app.ui.ButtonKind
import app.printdesk.desktop.app.ui.Card
import app.printdesk.desktop.app.ui.Field
import app.printdesk.desktop.app.ui.Ink
import app.printdesk.desktop.app.ui.Space
import app.printdesk.desktop.app.ui.Swatch
import app.printdesk.desktop.app.ui.Text
import app.printdesk.desktop.app.ui.Type
import app.printdesk.model.Adjustment
import app.printdesk.model.AdjustmentValue
import app.printdesk.model.JobPrint
import app.printdesk.model.PrintJob
import app.printdesk.model.PrintStatus
import app.printdesk.model.SliceOn
import app.printdesk.model.isActive
import com.slack.circuit.runtime.CircuitUiState
import com.slack.circuit.runtime.Navigator
import com.slack.circuit.runtime.presenter.Presenter
import com.slack.circuit.runtime.screen.Screen

/** One job: its prints, and everything that can be done with them. [from] names the screen that going back leads to. */
data class JobScreen(val jobId: String, val from: String = "Jobs") : Screen {
  data class State(
    val services: Services,
    val job: PrintJob?,
    /** What to say in place of a job that is not there. */
    val missing: String?,
    val from: String,
    val openProject: () -> Unit,
    val leave: () -> Unit,
  ) : CircuitUiState
}

class JobPresenter(private val screen: JobScreen, private val navigator: Navigator, private val services: Services) : Presenter<JobScreen.State> {
  @Composable
  override fun present(): JobScreen.State {
    var asked by remember { mutableIntStateOf(0) }
    var looked by remember { mutableStateOf(false) }
    KeepJobsFresh(services, asked, jobId = screen.jobId)
    KeepMachinesRead(services, asked)
    LaunchedEffect(Unit) {
      services.jobs.refreshJob(screen.jobId)
      looked = true
      services.jobs.learnAdjustments()
      services.jobs.learnSlicing()
    }
    LaunchedEffect(Unit) {
      services.commands.collect { command -> if (command == Command.Reload) asked++ else navigator.answer(command, services) }
    }
    val job = services.jobs.job(screen.jobId)
    val missing = if (!looked) "Loading…" else if (services.jobs.unread == null) "This job is no longer on the server." else null
    return JobScreen.State(
      services, job, missing, screen.from,
      openProject = {
        navigator.resetRoot(ProjectsScreen)
        job?.let { navigator.goTo(ProjectScreen(it.projectId)) }
      },
      leave = { navigator.pop() },
    )
  }
}

@Composable
fun JobUi(state: JobScreen.State, modifier: Modifier = Modifier) {
  val services = state.services
  val jobs = services.jobs
  val job = state.job
  var renaming by remember { mutableStateOf(false) }
  var wrongName by remember { mutableStateOf<String?>(null) }
  Toolbar(
    state.from, job?.name ?: "Job", note = machinesNote(services),
    rename = job?.let {
      Rename(
        renaming, wrongName, what = "Job name",
        start = { renaming = true; wrongName = null },
        cancel = { renaming = false },
        save = { typed ->
          val name = typed.trim()
          wrongName = if (name.isEmpty()) "A job needs a name." else if (name.length > NewJobForm.MAX_NAME) "At most ${NewJobForm.MAX_NAME} characters." else null
          if (wrongName == null) {
            if (name == job.name) renaming = false else jobs.saveDetails(job, name, job.orderRef, job.note) { renaming = false }
          }
        },
      )
    },
  )
  if (job == null) {
    Column(modifier.fillMaxSize().padding(Space.l), verticalArrangement = Arrangement.spacedBy(Space.m)) {
      JobProblems(services)
      state.missing?.let { Text(it, style = Type.muted) }
    }
    return
  }
  Column(modifier.fillMaxSize()) {
    Actions(state, job)
    Divider()
    Row(Modifier.weight(1f)) {
      BoxWithConstraints(Modifier.weight(1f).fillMaxHeight()) {
        val wide = maxWidth >= 860.dp
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(Space.l), verticalArrangement = Arrangement.spacedBy(Space.m)) {
          JobProblems(services)
          for (copies in job.prints.groupBy { it.plateId }.values) PlateCard(services, job, copies, wide)
          val fromServer = job.prints.any { services.watch.takesFromServer(it.machineId) }
          Text(
            (if (fromServer) "Send from server has the server put the file on the machine and start it, after a check. " else "") + "Send opens the check before printing, then ${services.driver.name}. A copy can change machine until it is sent.",
            style = Type.muted,
          )
        }
      }
      Divider(vertical = true)
      Rail(state, job)
    }
  }
}

@Composable
private fun Actions(state: JobScreen.State, job: PrintJob) {
  val services = state.services
  val jobs = services.jobs
  // Deleting cannot be undone, so it takes a second press.
  var sure by remember(job.id) { mutableStateOf(false) }
  Row(Modifier.fillMaxWidth().padding(horizontal = Space.l, vertical = Space.s), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
    StatusPill(job.status, job.progress, job.name)
    Column(Modifier.weight(1f).padding(start = Space.xs), verticalArrangement = Arrangement.spacedBy(2.dp)) {
      Text(job.summary(), style = Type.muted, maxLines = 1)
      job.timing(ticking(services.now), services::machineAt)?.let { Text(it, maxLines = 1) }
    }
    if (sure) {
      Text("Its files on this computer go too.", style = Type.muted, maxLines = 1)
      Button("Really delete?", { jobs.delete(job) { state.leave() } }, kind = ButtonKind.Danger)
      Button("Keep it", { sure = false })
    } else {
      // For when the server cannot, which is most often so for all of them alike.
      val stuck = job.prints.filter { it.status == PrintStatus.FAILED && it.sliceOn == SliceOn.SERVER }
      if (stuck.size > 1) Button("Slice all here", { jobs.sliceHere(job, stuck) })
      Button("Re-slice", { jobs.reslice(job) }, enabled = job.prints.any { it.status == PrintStatus.READY || it.status == PrintStatus.FAILED })
      Button("Duplicate", { services.newJob = NewJobSeed(job.projectId, from = job) }, enabled = services.recent.any { it.id == job.projectId })
      Button("Mark done", { jobs.markDone(job) }, enabled = job.prints.any { it.status.isActive })
      Button("Delete", { sure = true }, kind = ButtonKind.Danger)
    }
  }
}

/** A plate of the job, with a line for each copy. */
@Composable
private fun PlateCard(services: Services, job: PrintJob, copies: List<JobPrint>, wide: Boolean) {
  val plate = copies.first()
  Card(Modifier.fillMaxWidth()) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
      Text(plate.plateName, style = Type.heading, maxLines = 1)
      val printers = copies.map { it.printerName }.distinct().joinToString(", ")
      Text("${if (copies.size == 1) "1 copy" else "${copies.size} copies"} · ${if (copies.all { it.slice != null }) "sliced for" else "for"} $printers · ${copies.map { it.engine.label }.distinct().joinToString(" and ")}", Modifier.weight(1f), style = Type.muted, maxLines = 1)
      // Copies for different printers are sliced apart, and then one set of numbers is not true of all.
      copies.map { it.slice }.distinctBy { it?.fingerprint }.singleOrNull()?.let { slice ->
        val slots = services.slotsOf(job, plate.plateId)?.takeIf { it.size == slice.filamentGrams.size }
        if (wide) slots?.zip(slice.filamentGrams)?.forEach { (slot, weight) ->
          Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Swatch(slot.hex)
            Text(slot.colorName, maxLines = 1)
            Text(grams(weight), style = Type.mono.copy(color = Ink.muted), maxLines = 1)
          }
        }
        Text("${duration(slice.seconds)} · ${grams(slice.grams)}" + if (copies.size > 1) " each" else "", style = Type.mono, maxLines = 1)
      }
    }
    for (print in copies) {
      Divider()
      CopyLine(services, job, print, copies.size, wide)
    }
  }
}

@Composable
private fun CopyLine(services: Services, job: PrintJob, print: JobPrint, of: Int, wide: Boolean) {
  val copy: @Composable () -> Unit = { Text("${print.copy} of $of", Modifier.width(52.dp), style = Type.heading, maxLines = 1) }
  val status: @Composable () -> Unit = {
    Box(Modifier.width(150.dp)) { StatusPill(print.status, print.progress, "Status of ${job.nameOf(print)}", choices = print.statusChoices(), sending = services.jobs.isServerSending(print)) { if (it != print.status) services.jobs.setStatus(job, print, it) } }
  }
  val note: @Composable (Modifier) -> Unit = { modifier ->
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
      PrintNote(services, job, print)
      if (print.status == PrintStatus.PRINTING) print.progress?.let { Progress(it) }
    }
  }
  val code: @Composable () -> Unit = { Text(print.code, style = Type.mono.copy(color = Ink.muted), maxLines = 1) }
  if (wide) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
      copy()
      PrintMachine(services, job, print, Modifier.width(190.dp))
      status()
      note(Modifier.weight(1f))
      code()
      PrintActions(services, job, print)
    }
  } else {
    Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(Space.s)) {
      Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
        copy()
        PrintMachine(services, job, print, Modifier.weight(1f))
        status()
        PrintActions(services, job, print)
      }
      Row(Modifier.padding(start = 64.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
        note(Modifier.weight(1f))
        code()
      }
    }
  }
}

@Composable
internal fun Progress(percent: Int) {
  val shape = RoundedCornerShape(2.dp)
  Box(Modifier.fillMaxWidth().widthIn(max = 200.dp).height(4.dp).clip(shape).background(Ink.border)) {
    Box(Modifier.fillMaxWidth(percent.coerceIn(0, 100) / 100f).fillMaxHeight().background(Ink.text))
  }
}

@Composable
private fun Fact(label: String, value: String, mono: Boolean = false) = Column(Modifier.semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(2.dp)) {
  Text(label, style = Type.label)
  Text(value, style = if (mono) Type.mono else Type.body)
}

/** The right-hand pane: what the job is, as it was made. */
@Composable
private fun Rail(state: JobScreen.State, job: PrintJob) {
  val services = state.services
  Column(Modifier.width(280.dp).fillMaxHeight().background(Ink.sunken).verticalScroll(rememberScrollState()).padding(Space.l), verticalArrangement = Arrangement.spacedBy(Space.m)) {
    val plates = job.prints.distinctBy { it.plateId }
    var looking by remember(job.id) { mutableStateOf(plates.first().plateId) }
    val shown = plates.firstOrNull { it.plateId == looking } ?: plates.first()
    // The model knows its slots by id, and the job by name.
    val names = services.recent.firstOrNull { it.id == job.projectId }?.versions?.firstOrNull { it.id == job.versionId }?.slots.orEmpty().associate { it.id to it.name }
    PlateModel(services, job.projectId, shown.plateId, shown.plateName, { id -> job.slots.firstOrNull { it.slot == names[id] }?.hex }, Modifier.fillMaxWidth().height(150.dp).clip(RoundedCornerShape(Space.radius)))
    if (plates.size > 1) Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) { for (plate in plates) Chip(plate.plateName, plate == shown) { looking = plate.plateId } }

    var editing by remember(job.id) { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
      Text("DETAILS", Modifier.weight(1f), style = Type.label)
      if (!editing) Button("Edit", { editing = true })
    }
    if (editing) {
      var order by remember { mutableStateOf(job.orderRef.orEmpty()) }
      var note by remember { mutableStateOf(job.note.orEmpty()) }
      Field("Order reference", order, { order = it }, placeholder = "None")
      Field("Note", note, { note = it }, placeholder = "Anything to remember")
      Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
        Button("Save", { services.jobs.saveDetails(job, job.name, order.trim().ifEmpty { null }, note.trim().ifEmpty { null }) { editing = false } }, kind = ButtonKind.Primary)
        Button("Cancel", { editing = false })
      }
    } else {
      Fact("Order reference", job.orderRef ?: "None")
      job.note?.let { Fact("Note", it) }
    }
    Fact("Job code", job.code, mono = true)
    Fact("Quantity", if (plates.size == 1) "${job.quantity}" else "${job.quantity} of each plate")
    Fact("Created", moment(job.createdAtEpochMillis, services.now()).replaceFirstChar { it.uppercase() }.replace("At ", "Today at "))
    Divider()
    Text("OPTIONS", style = Type.label)
    // The colors are listed below, so only the other choices are named here.
    val colorIds = job.slots.map { it.colorId }.toSet()
    Text((listOf(job.colorwayName ?: "The defaults") + job.choices.values.filter { it !in colorIds && services.isShape(job, it) }).joinToString(" · "))
    for (slot in job.slots) {
      Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
        Swatch(slot.hex)
        Text(listOfNotNull(slot.materialName, slot.colorName).joinToString(" "), Modifier.weight(1f), maxLines = 1)
        Text(slot.slot, style = Type.muted, maxLines = 1)
      }
    }
    for (each in services.jobs.adjustments.orEmpty()) Fact(each.label, job.says(each))
    Divider()
    job.totals()?.let { (seconds, weight) ->
      Row {
        Text("In all", Modifier.weight(1f), style = Type.muted)
        Text("${duration(seconds)} · ${grams(weight)}", style = Type.mono)
      }
    }
    Button("Open project", state.openProject, Modifier.fillMaxWidth())
  }
}

/** What the job has an adjustment set to. Which plates it changes depends on their recipes, so that is said along with it. */
private fun PrintJob.says(adjustment: Adjustment): String {
  // Whether the printer's preset has it after all is only known where the package is made; that it has is the rule.
  if (prints.none { it.engine in adjustment.engines }) return adjustment.notNeeded
  val own = adjustments[adjustment.id]
  val on = (own ?: adjustment.default) == AdjustmentValue.ON
  return (if (on) "On" else "Off") + (if (own == null) " by default" else "") + if (on) ", for ${adjustment.appliesTo}" else ""
}

/** Whether an answer names a shape, such as a variant. A color's answer is an id, which says nothing to a person. */
private fun Services.isShape(job: PrintJob, answer: String): Boolean =
  recent.firstOrNull { it.id == job.projectId }?.options?.any { option -> option.choices.any { it.name == answer } } == true
