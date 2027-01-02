package app.printdesk.desktop.app.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.printdesk.desktop.MachineUnread
import app.printdesk.desktop.ServerRefusal
import app.printdesk.desktop.app.Command
import app.printdesk.desktop.app.Divider
import app.printdesk.desktop.app.KeepJobsFresh
import app.printdesk.desktop.app.POLL
import app.printdesk.desktop.app.Services
import app.printdesk.desktop.app.Toolbar
import app.printdesk.desktop.app.ui.Button
import app.printdesk.desktop.app.ui.ButtonKind
import app.printdesk.desktop.app.ui.Card
import app.printdesk.desktop.app.ui.Field
import app.printdesk.desktop.app.ui.Ink
import app.printdesk.desktop.app.ui.Notice
import app.printdesk.desktop.app.ui.Select
import app.printdesk.desktop.app.ui.Space
import app.printdesk.desktop.app.ui.Swatch
import app.printdesk.desktop.app.ui.Text
import app.printdesk.desktop.app.ui.Tone
import app.printdesk.desktop.app.ui.Type
import app.printdesk.desktop.code
import app.printdesk.desktop.isBusy
import app.printdesk.model.JobPrint
import app.printdesk.model.MachinePrint
import app.printdesk.model.PrintJob
import app.printdesk.model.PrintStatus
import app.printdesk.model.Printer
import app.printdesk.status.Camera
import app.printdesk.status.LanSending
import app.printdesk.status.Machine
import app.printdesk.status.MachineStatus
import app.printdesk.status.MachineTest
import app.printdesk.status.Machines
import app.printdesk.status.PrinterState
import app.printdesk.status.SaveMachine
import app.printdesk.status.StatusProblem
import app.printdesk.status.TestMachine
import app.printdesk.status.Tray
import com.slack.circuit.runtime.CircuitUiEvent
import com.slack.circuit.runtime.CircuitUiState
import com.slack.circuit.runtime.Navigator
import com.slack.circuit.runtime.presenter.Presenter
import com.slack.circuit.runtime.screen.Screen
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext

/** The physical printers on the network (D96, D98): what each is doing and has loaded, and adding, changing and deleting them. */
data object MachinesScreen : Screen {
  data class State(
    val loading: Boolean,
    val printers: List<Printer>,
    val machines: List<Machine>,
    /** Why the server can neither read machines nor save them, or null when it can. */
    val unavailable: String?,
    /** What each machine last said, by its id. */
    val readings: Map<String, Reading>,
    /** The machine being added or changed, while that is open. */
    val form: Form?,
    val busy: String?,
    val result: String?,
    val error: String?,
    /** True while the server tells of every change, so that what is shown is how it is. */
    val live: Boolean = false,
    val view: View = View.Live,
    /** What there is to print on each machine, by its id. */
    val work: Map<String, Work> = emptyMap(),
    /** True once the jobs have been read, so that none is none. */
    val workKnown: Boolean = false,
    /** Whether the server sends prints to each machine, by its id. Without one the server is too old to, or has not said yet. */
    val sending: Map<String, LanSending> = emptyMap(),
    /** The machine for which that is being switched. */
    val switching: String? = null,
    /** How each machine's camera stands, by its id, and the one that is being tried. Without one the server is too old to show it, or has not said yet. */
    val cameras: Map<String, Camera> = emptyMap(),
    val trying: String? = null,
    /** For the cameras, which are looked through apart from everything else here. */
    val services: Services? = null,
    val eventSink: (Event) -> Unit,
  ) : CircuitUiState

  /** How the machines are now, or how they were added. */
  enum class View { Live, Setup }

  /** A print, with what it takes to name its job. */
  data class Print(val jobId: String, val jobName: String, val projectName: String, val printName: String, val print: JobPrint)

  /** The print a machine is at, those that are to go to it, and the last that ended on it, the newest first. */
  data class Work(val running: Print? = null, val next: List<Print> = emptyList(), val ended: List<Print> = emptyList())

  /** [failure] is why the server could not be asked. A machine it asked and could not read says so in [status]. */
  data class Reading(val reading: Boolean, val status: MachineStatus? = null, val failure: String? = null)

  /** How an open form is getting on. What is typed in it, the access code above all, stays in the form itself. */
  data class Form(
    /** Tells one opening of the form from the next. */
    val opening: Int,
    /** Null for a new machine. */
    val machine: Machine?,
    val doing: Doing? = null,
    /** What [test] came from. */
    val tried: Doing? = null,
    val test: MachineTest? = null,
    val refusal: String? = null,
    /** Why the access code has to be entered again, once the server has said so. */
    val codeNeeded: String? = null,
  )

  enum class Doing { Test, Save }

  sealed interface Event : CircuitUiEvent {
    data class Refresh(val id: String) : Event
    data object Add : Event
    data class Edit(val machine: Machine) : Event
    data class Delete(val machine: Machine) : Event
    /** What a test or a save was tried with has changed, so what it found no longer applies. */
    data object Changed : Event
    data object Close : Event
    data object OpenPresets : Event
    data class Show(val view: View) : Event
    data class OpenJob(val id: String) : Event
    /** Has the server send prints to a machine, or stop that. */
    data class SwitchSending(val machine: Machine, val on: Boolean) : Event
    /** Has the server show a machine's camera, or stop that. */
    data class SwitchCamera(val machine: Machine, val on: Boolean) : Event
    data class TryCamera(val machine: Machine) : Event

    // Neither is a data class, so that the access code cannot end up in a log through toString.
    class Test(val machine: TestMachine) : Event
    class Save(val machine: SaveMachine) : Event
  }
}

class MachinesPresenter(private val navigator: Navigator, private val services: Services) : Presenter<MachinesScreen.State> {
  /** [machines] is null when the server is from before machines. */
  private class Found(val printers: List<Printer>, val machines: Machines?)

  @Composable
  override fun present(): MachinesScreen.State {
    val session = services.session ?: return MachinesScreen.State(false, emptyList(), emptyList(), null, emptyMap(), null, null, null, "Not connected.", eventSink = {})
    var found by remember { mutableStateOf<Found?>(null) }
    var readings by remember { mutableStateOf(emptyMap<String, MachinesScreen.Reading>()) }
    var form by remember { mutableStateOf<MachinesScreen.Form?>(null) }
    var openings by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf<String?>(null) }
    var result by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var load by remember { mutableIntStateOf(0) }
    val reads = remember { HashMap<String, Job>() }
    var view by remember { mutableStateOf(MachinesScreen.View.Live) }
    var ended by remember { mutableStateOf<List<MachinePrint>?>(null) }
    var testing by remember { mutableStateOf<Job?>(null) }
    var sending by remember { mutableStateOf(emptyMap<String, LanSending>()) }
    var switching by remember { mutableStateOf<String?>(null) }
    var cameras by remember { mutableStateOf(emptyMap<String, Camera>()) }
    var trying by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    suspend fun list() {
      found = withContext(services.io) { Found(session.presets.printers(), session.machines.machines()) }
    }

    /** Has the server read one machine. A reading already under way is given up for this one. */
    fun read(id: String) {
      reads[id]?.cancel()
      readings = readings + (id to (readings[id] ?: MachinesScreen.Reading(true)).copy(reading = true))
      reads[id] = scope.launch {
        val reading = try {
          MachinesScreen.Reading(false, runInterruptible(services.io) { session.machines.machineStatus(id) })
        } catch (e: CancellationException) {
          throw e
        } catch (e: Exception) {
          MachinesScreen.Reading(false, failure = e.message ?: "The server did not answer.")
        }
        readings = readings + (id to reading)
      }
    }

    KeepJobsFresh(services, load)
    // A print ends by changing its status, and a job that is over is no longer among the active ones.
    val active = services.jobs.active
    val steps = active.flatMap { job -> job.prints.map { it.id to it.status } }
    LaunchedEffect(load, services.live.rounds, services.jobs.loaded, steps) {
      // It is an extra: the page is as good without it, and the next change asks again.
      try {
        ended = withContext(services.io) { session.machines.endedPrints() }
      } catch (e: CancellationException) {
        throw e
      } catch (_: Exception) {
      }
    }

    // Every machine is read when the screen opens and on Reload. Those the server tells of are read only when asked.
    var answered by remember { mutableIntStateOf(0) }
    LaunchedEffect(load, services.live.isUp, services.live.machines, services.live.settings) {
      val again = load > answered
      answered = load
      error = null
      try {
        list()
        val machines = found?.machines
        if (machines != null && machines.statusUnavailable == null) {
          for (machine in machines.machines) if (again || !services.live.isUp || services.watch.newer(machine.id, null) == null) read(machine.id)
        }
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        error = e.message ?: "The machines could not be read."
      }
    }

    // Without the live connection they are asked about again and again. The server answers from what it
    // has heard, but hurries to one it cannot read, so those are asked about less, and never one that waits for a person.
    LaunchedEffect(services.live.isUp) {
      var round = 0
      while (!services.live.isUp) {
        delay(POLL)
        round++
        val machines = found?.machines?.takeIf { it.statusUnavailable == null } ?: continue
        for (machine in machines.machines) {
          val last = readings[machine.id]
          val problem = last?.status?.problem
          if (last?.reading == true || problem?.kind?.needsPerson == true || (problem != null && round % 4 != 0)) continue
          read(machine.id)
        }
      }
    }

    // What a machine says of itself can change while someone stands at it with Setup open. The server answers from what it has heard.
    LaunchedEffect(view, load, found) {
      while (view == MachinesScreen.View.Setup) {
        for (machine in found?.machines?.takeIf { it.statusUnavailable == null }?.machines.orEmpty()) {
          try {
            val now = withContext(services.io) { session.machines.lanSending(machine.id) }
            if (now != null && switching != machine.id) sending = sending + (machine.id to now)
            val camera = withContext(services.io) { session.machines.camera(machine.id) }
            if (camera != null && switching != machine.id) cameras = cameras + (machine.id to camera)
          } catch (e: CancellationException) {
            throw e
          } catch (_: Exception) {
            // What was known stands.
          }
        }
        delay(POLL)
      }
    }

    LaunchedEffect(Unit) {
      services.commands.collect { command ->
        when (command) {
          Command.Reload -> { result = null; load++ }
          Command.Back -> navigator.resetRoot(ProjectsScreen)
          Command.Primary -> services.chrome.act()
          Command.Presets -> navigator.resetRoot(PresetsScreen)
          Command.Machines -> Unit
          Command.MoveProjectUp, Command.MoveProjectDown -> Unit // The sidebar's.
          Command.Disconnect -> {
            services.disconnect()
            navigator.resetRoot(ConnectScreen)
          }
        }
      }
    }

    fun open(machine: Machine?) {
      if (form == null) form = MachinesScreen.Form(++openings, machine)
      result = null
      error = null
    }

    /** Changes the form [opening] is of, if it is still the one that is open. */
    fun update(opening: Int, change: (MachinesScreen.Form) -> MachinesScreen.Form) {
      form = form?.let { if (it.opening == opening) change(it) else it }
    }

    /** Starts a test or a save from the open form; null when one is already going. */
    fun start(doing: MachinesScreen.Doing): MachinesScreen.Form? =
      form?.takeIf { it.doing == null }?.also { form = it.copy(doing = doing, tried = doing, test = null, refusal = null) }

    val current = found
    val machines = current?.machines
    val shown = machines?.machines.orEmpty().mapNotNull { machine ->
      val read = readings[machine.id]
      val told = services.watch.newer(machine.id, read?.status)
      (if (told == null) read else MachinesScreen.Reading(read?.reading == true, told))?.let { machine.id to it }
    }.toMap()
    return MachinesScreen.State(
      loading = current == null && error == null,
      printers = current?.printers.orEmpty(),
      machines = machines?.machines.orEmpty(),
      unavailable = if (current != null && machines == null) "This server is older than the app and has no machines yet. Update the server, then reload." else machines?.statusUnavailable,
      readings = shown,
      form = form,
      busy = busy,
      result = result,
      error = error,
      live = services.live.isUp,
      view = view,
      work = machines?.machines.orEmpty().associate { it.id to workOf(it, shown[it.id]?.status, active, ended.orEmpty()) },
      workKnown = services.jobs.loaded,
      sending = sending,
      switching = switching,
      cameras = cameras,
      trying = trying,
      services = services,
    ) { event ->
      when (event) {
        is MachinesScreen.Event.Refresh -> read(event.id)
        MachinesScreen.Event.Add -> open(null)
        is MachinesScreen.Event.Edit -> open(event.machine)
        MachinesScreen.Event.Changed -> form = form?.copy(test = null, refusal = null)
        MachinesScreen.Event.Close -> {
          // Nobody is waiting for a test any more. A save goes on, as the server may have made it by now.
          testing?.cancel()
          form = null
        }
        MachinesScreen.Event.OpenPresets -> navigator.resetRoot(PresetsScreen)
        is MachinesScreen.Event.Show -> view = event.view
        is MachinesScreen.Event.OpenJob -> navigator.goTo(JobScreen(event.id, from = "Machines"))
        is MachinesScreen.Event.SwitchSending -> if (switching == null) {
          switching = event.machine.id
          error = null
          result = null
          scope.launch {
            try {
              sending = sending + (event.machine.id to withContext(services.io) { session.machines.switchLanSending(event.machine.id, event.on) })
              list()
              // The jobs' pages go by this one.
              services.watch.list()
            } catch (e: CancellationException) {
              throw e
            } catch (e: Exception) {
              error = "Sending from the server was not switched for ${event.machine.name}: ${e.message ?: "the server did not answer"}"
            } finally {
              switching = null
            }
          }
        }
        is MachinesScreen.Event.SwitchCamera, is MachinesScreen.Event.TryCamera -> if (switching == null) {
          val (machine, on) = if (event is MachinesScreen.Event.SwitchCamera) event.machine to event.on else (event as MachinesScreen.Event.TryCamera).machine to null
          switching = machine.id
          if (on == null) trying = machine.id
          error = null
          result = null
          scope.launch {
            try {
              cameras = cameras + (machine.id to withContext(services.io) { if (on == null) session.machines.testCamera(machine.id) else session.machines.switchCamera(machine.id, on) })
              services.cameras.forget()
              if (on != null) {
                list()
                services.watch.list()
              }
            } catch (e: CancellationException) {
              throw e
            } catch (e: Exception) {
              error = "The camera of ${machine.name} was not ${if (on == null) "tried" else "switched"}: ${e.message ?: "the server did not answer"}"
            } finally {
              switching = null
              trying = null
            }
          }
        }
        is MachinesScreen.Event.Test -> start(MachinesScreen.Doing.Test)?.let { mine ->
          testing = scope.launch {
            try {
              val test = runInterruptible(services.io) { session.machines.testMachine(event.machine) }
              update(mine.opening) { it.copy(doing = null, test = test) }
            } catch (e: CancellationException) {
              throw e
            } catch (e: Exception) {
              update(mine.opening) { it.copy(doing = null, refusal = e.message ?: "The server did not answer.") }
            }
          }
        }
        is MachinesScreen.Event.Save -> start(MachinesScreen.Doing.Save)?.let { mine ->
          scope.launch {
            val saved = try {
              withContext(services.io) { session.machines.saveMachine(mine.machine?.id, event.machine) }
            } catch (e: CancellationException) {
              throw e
            } catch (e: Exception) {
              val why = e.message ?: "The server did not answer."
              when {
                // Closed meanwhile, so the screen has to say it.
                form?.opening != mine.opening -> error = "${event.machine.name} was not saved: $why"
                mine.machine != null && e is ServerRefusal && e.status == 409 -> update(mine.opening) { it.copy(doing = null, codeNeeded = why) }
                else -> update(mine.opening) { it.copy(doing = null, refusal = why, test = (e as? MachineUnread)?.test) }
              }
              return@launch
            }
            if (form?.opening == mine.opening) form = null
            result = if (mine.machine == null) "Added ${saved.name}." else "Saved ${saved.name}."
            try {
              list()
            } catch (e: CancellationException) {
              throw e
            } catch (e: Exception) {
              error = e.message ?: "The machines could not be read."
            }
            // What it said before may have been at another address.
            read(saved.id)
          }
        }
        is MachinesScreen.Event.Delete -> if (busy == null) {
          busy = "Deleting…"
          result = null
          error = null
          scope.launch {
            try {
              withContext(services.io) { session.machines.deleteMachine(event.machine.id) }
              reads.remove(event.machine.id)?.cancel()
              readings = readings - event.machine.id
              result = "Deleted ${event.machine.name}."
              list()
            } catch (e: CancellationException) {
              throw e
            } catch (e: Exception) {
              error = if (result == null) "${event.machine.name} was not deleted: ${e.message ?: "the server did not answer"}" else e.message
            }
            busy = null
          }
        }
      }
    }
  }
}

/** The print a machine is at, when it is one of Printdesk's that is still under way. */
internal fun Services.runningOn(machine: Machine, status: MachineStatus?): MachinesScreen.Print? = workOf(machine, status, jobs.active, emptyList()).running

private fun workOf(machine: Machine, status: MachineStatus?, active: List<PrintJob>, ended: List<MachinePrint>): MachinesScreen.Work {
  fun PrintJob.named(print: JobPrint) = MachinesScreen.Print(id, name, projectName, nameOf(print), print)
  fun MachinePrint.named() = MachinesScreen.Print(jobId, jobName, projectName, if (quantity == 1) print.plateName else "${print.plateName} ${print.copy} of $quantity", print)
  val code = status?.code?.takeIf { status.state?.isBusy == true }
  // Someone can have marked it done while it still prints, and then it is among those that ended.
  val running = code?.let {
    active.firstNotNullOfOrNull { job -> job.prints.firstOrNull { it.code == code }?.let(job::named) } ?: ended.firstOrNull { it.print.code == code }?.named()
  }
  // Oldest job first, as they are to be printed, and those the printer already has before those.
  val next = active.asReversed().flatMap { job -> job.prints.map(job::named) }.filter {
    it.print.machineId == machine.id && it.print.code != code && (it.print.status == PrintStatus.SENT || it.print.status == PrintStatus.READY)
  }.sortedBy { it.print.status != PrintStatus.SENT }
  return MachinesScreen.Work(running, next, ended.filter { it.print.machineId == machine.id && it.print.code != code }.map { it.named() })
}

@Composable
fun MachinesUi(state: MachinesScreen.State, modifier: Modifier = Modifier) {
  // Without a machine, or the means to read one, there is only setting up to do.
  val settled = !state.loading && state.machines.isNotEmpty() && state.unavailable == null
  val setup = !settled || state.view == MachinesScreen.View.Setup
  val canAdd = !state.loading && state.printers.isNotEmpty() && state.unavailable == null
  // A server from before machines answers with none and an error, so there is nothing to add to.
  Toolbar("Machines", note = state.busy, action = if (state.printers.isEmpty() || !setup) null else "Add machine", enabled = canAdd && state.busy == null, onAction = { state.eventSink(MachinesScreen.Event.Add) })
  state.form?.let { form -> key(form.opening) { MachineForm(form, state.printers, state.eventSink) } }
  Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(Space.l), verticalArrangement = Arrangement.spacedBy(Space.m)) {
    if (settled) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
      Segments(listOf(MachinesScreen.View.Live to "Now", MachinesScreen.View.Setup to "Setup"), state.view) { state.eventSink(MachinesScreen.Event.Show(it)) }
      Text(if (setup) "" else state.inShort(), Modifier.weight(1f), style = Type.muted, maxLines = 1)
      val readAt = state.readings.values.mapNotNull { it.status?.readAtEpochMillis }.minOrNull()
      if (!setup) Text(if (state.live) "Live" else if (readAt == null) "Not live" else "Not live, read at ${timeOf(readAt)}", style = Type.label, maxLines = 1)
    }
    if (setup) Text(
      "A machine is one physical printer on your network. A printer, made under Presets, is what plates are sliced for, and several machines can be the same one. Adding machines lets Printdesk read what each has loaded.",
      Modifier.widthIn(max = 720.dp), style = Type.muted,
    )
    state.error?.let { Notice(listOf(it), Tone.Bad) }
    state.unavailable?.let { Notice(listOf(it), Tone.Warning) }
    state.result?.let { Notice(listOf(it), Tone.Good) }
    when {
      state.loading -> Text("Reading the server's machines…", style = Type.muted)
      (state.error != null || state.unavailable != null) && state.machines.isEmpty() -> Unit
      state.printers.isEmpty() -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
        Text("No printers yet. They come first, from Presets: every machine is one of them.", style = Type.muted)
        Button("Open Presets", { state.eventSink(MachinesScreen.Event.OpenPresets) })
      }
      state.machines.isEmpty() -> Text("No machines yet. Add the first to see what it has loaded.", style = Type.muted)
    }
    if (!setup) return@Column MachineCards(state)
    for (printer in state.printers) {
      val machines = state.machines.filter { it.printerId == printer.id }
      if (machines.isEmpty()) continue
      Text(printer.name, Modifier.padding(top = Space.s), style = Type.heading, maxLines = 1)
      Card(Modifier.fillMaxWidth()) {
        machines.forEachIndexed { index, machine ->
          if (index > 0) Divider()
          key(machine.id) { MachineRow(machine, state) }
        }
      }
    }
  }
}

/** The middle of a long serial says least; the ends are what tell machines apart. */
private fun shortSerial(serial: String) = if (serial.length > 11) "${serial.take(5)}…${serial.takeLast(4)}" else serial

@Composable
private fun MachineRow(machine: Machine, state: MachinesScreen.State) {
  var confirming by remember { mutableStateOf(false) }
  val readable = state.unavailable == null
  val reading = state.readings[machine.id]
  val status = reading?.status
  Column(Modifier.fillMaxWidth().padding(horizontal = Space.l, vertical = Space.m), verticalArrangement = Arrangement.spacedBy(Space.s)) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
      Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(machine.name, style = Type.heading, maxLines = 1)
        if (machine.issuerVerified == false) Text("Issuer not verified", style = Type.label.copy(color = Ink.warn), maxLines = 1)
        Text("${machine.host} · ${shortSerial(machine.serial)}", style = Type.mono.copy(color = Ink.muted), maxLines = 1)
      }
      if (readable) {
        if (status != null) Text(if (state.live && status.state != null) "Live" else (if (status.state == null) "Tried at " else "Read at ") + timeOf(status.readAtEpochMillis), style = Type.label, maxLines = 1)
        val busy = reading?.reading == true
        Button(if (busy) "Reading…" else "Refresh", { state.eventSink(MachinesScreen.Event.Refresh(machine.id)) }, Modifier.semantics { contentDescription = "Refresh ${machine.name}" }, enabled = !busy)
      }
      Button("Edit", { confirming = false; state.eventSink(MachinesScreen.Event.Edit(machine)) }, Modifier.semantics { contentDescription = "Edit ${machine.name}" }, enabled = readable && state.busy == null)
      Button(
        if (confirming) "Really delete?" else "Delete",
        { if (confirming) { confirming = false; state.eventSink(MachinesScreen.Event.Delete(machine)) } else confirming = true },
        Modifier.semantics { contentDescription = "Delete ${machine.name}" }, enabled = state.busy == null,
      )
    }
    if (confirming) Text("Its access code is forgotten with it.", style = Type.muted)
    if (!readable) return@Column
    state.sending[machine.id]?.let { SendSwitch(machine, it, state.switching != null) { on -> state.eventSink(MachinesScreen.Event.SwitchSending(machine, on)) } }
    state.cameras[machine.id]?.let { camera ->
      CameraSwitch(
        machine, camera, state.switching != null, state.trying == machine.id, System.currentTimeMillis(),
        onSwitch = { on -> state.eventSink(MachinesScreen.Event.SwitchCamera(machine, on)) }, onTry = { state.eventSink(MachinesScreen.Event.TryCamera(machine)) },
      )
    }
    val problem = reading?.failure ?: status?.problem?.message
    when {
      problem != null -> Notice(listOf(problem), Tone.Warning)
      status?.state != null -> Summary(status.state!!)
      else -> Text("Reading its status…", style = Type.muted)
    }
  }
}

/** What a machine is doing, and what it has loaded. */
@Composable
private fun Summary(state: PrinterState) {
  Column(verticalArrangement = Arrangement.spacedBy(Space.s)) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
      Dot(state.dot())
      Text(state.words(), maxLines = 1)
      val nozzles = state.nozzles.mapNotNull { it.diameterMm }
      val more = listOfNotNull(
        // The last print's name says nothing about an idle printer.
        state.jobName?.takeIf { state.isBusy && it.isNotBlank() },
        if (nozzles.isEmpty()) null else nozzles.joinToString(" and ") { "$it mm" } + if (nozzles.size > 1) " nozzles" else " nozzle",
      )
      if (more.isNotEmpty()) Text(more.joinToString(" · "), Modifier.weight(1f), style = Type.muted, maxLines = 1)
    }
    if (state.amsUnits.isEmpty() && state.externalSpools.isEmpty()) Text("No spools reported.", style = Type.muted)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.s), verticalArrangement = Arrangement.spacedBy(Space.s)) {
      for (unit in state.amsUnits) Spools(amsName(unit.id), unit.trays, numbered = unit.trays.size > 1)
      if (state.externalSpools.isNotEmpty()) Spools("External spool", state.externalSpools, numbered = false)
    }
  }
}

@Composable
private fun Spools(name: String, trays: List<Tray>, numbered: Boolean) {
  val shape = RoundedCornerShape(Space.radius)
  Column(Modifier.clip(shape).background(Ink.ground).border(1.dp, Ink.border, shape).padding(Space.s), verticalArrangement = Arrangement.spacedBy(6.dp)) {
    Text(name, style = Type.label, maxLines = 1)
    Row {
      for (tray in trays) {
        val material = tray.material()
        val left = tray.left()
        Column(
          Modifier.width(70.dp).semantics(mergeDescendants = true) { contentDescription = "${tray.place()}: ${tray.saidAloud()}" },
          horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
          Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
            if (numbered) Text("${tray.position + 1}", style = Type.label.copy(color = Ink.subtle))
            if (tray.isEmpty) Box(Modifier.size(20.dp).border(1.dp, Ink.border, CircleShape)) else Swatch(tray.colorHex.orEmpty(), Modifier.size(20.dp))
          }
          Text(material, style = Type.label.copy(color = if (tray.isEmpty) Ink.subtle else Ink.text, textAlign = TextAlign.Center), maxLines = 2)
          if (left != null) Text(left, style = Type.label, maxLines = 1)
        }
      }
    }
  }
}

/**
 * Adds a machine, or changes one. The access code is only ever typed: it is never filled in, is held
 * here alone, and goes when the form does.
 */
@Composable
private fun MachineForm(form: MachinesScreen.Form, printers: List<Printer>, eventSink: (MachinesScreen.Event) -> Unit) {
  val machine = form.machine
  var name by remember { mutableStateOf(machine?.name.orEmpty()) }
  var printerId by remember { mutableStateOf(machine?.printerId ?: printers.singleOrNull()?.id) }
  var host by remember { mutableStateOf(machine?.host.orEmpty()) }
  var serial by remember { mutableStateOf(machine?.serial.orEmpty()) }
  var code by remember { mutableStateOf("") }
  // The one certificate someone has agreed to although its issuer is unknown.
  var accepted by remember { mutableStateOf<String?>(null) }
  val idle = form.doing == null
  // Compared as the server keeps it. A different serial is a different physical printer (D96).
  val otherSerial = machine != null && serial.trim().uppercase() != machine.serial
  val codeRequired = machine == null || otherSerial || form.codeNeeded != null
  val addressed = host.isNotBlank() && serial.isNotBlank()
  val close = { eventSink(MachinesScreen.Event.Close) }
  val canSave = idle && name.isNotBlank() && printerId != null && addressed && (!codeRequired || code.isNotBlank())
  val changed = {
    accepted = null
    eventSink(MachinesScreen.Event.Changed)
  }
  val test = { eventSink(MachinesScreen.Event.Test(TestMachine(host, serial, code, accepted))) }
  val save = {
    printerId?.let { eventSink(MachinesScreen.Event.Save(SaveMachine(name.trim(), it, host, serial, code.ifBlank { null }, accepted))) }
    Unit
  }

  // A press outside does nothing, so that what was typed is not lost to a stray one.
  Dialog(onDismissRequest = close, properties = DialogProperties(dismissOnClickOutside = false)) {
    val shape = RoundedCornerShape(14.dp)
    Column(Modifier.width(600.dp).heightIn(max = 600.dp).clip(shape).background(Ink.ground).border(1.dp, Ink.border, shape)) {
      Text(if (machine == null) "Add a machine" else "Edit ${machine.name}", Modifier.padding(horizontal = Space.l, vertical = Space.m), style = Type.heading, maxLines = 1)
      Divider()
      Column(Modifier.weight(1f, fill = false).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = Space.l, vertical = Space.m), verticalArrangement = Arrangement.spacedBy(Space.m)) {
        Row(horizontalArrangement = Arrangement.spacedBy(Space.m)) {
          Field("Name", name, { name = it }, Modifier.weight(1f), placeholder = "Such as Left P1S", description = "Machine name", enabled = idle)
          Select("Printer", listOf<Pair<String?, String>>(null to "Choose which it is").filter { printerId == null } + printers.map { it.id to it.name }, printerId, { printerId = it }, Modifier.weight(1f), enabled = idle)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(Space.m)) {
          Field("Address", host, { if (it != host) { host = it; changed() } }, Modifier.weight(1f), placeholder = "192.0.2.10", enabled = idle)
          Field("Serial number", serial, { if (it != serial) { serial = it; changed() } }, Modifier.weight(1f), placeholder = "01P00A000000000", enabled = idle)
        }
        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
          Field("Access code", code, { if (it != code) { code = it; changed() } }, Modifier.weight(1f), secret = true, enabled = idle)
          val hint = when {
            machine == null -> "Stored encrypted, and never shown again."
            otherSerial -> "Needed: a different serial is a different printer."
            form.codeNeeded != null -> "Needed again."
            else -> "Leave empty to keep the current one."
          }
          Text(hint, Modifier.weight(1f).padding(bottom = 9.dp), style = Type.muted)
        }
        form.codeNeeded?.let { Notice(listOf(it), Tone.Warning) }
        if (machine == null) Text("The serial number and access code are in the printer's own settings. LAN Only mode does not need to be on.", style = Type.muted)
        form.refusal?.let { Notice(listOf(it), Tone.Bad) }
        form.test?.let { result ->
          val again = form.tried == MachinesScreen.Doing.Test
          TestResult(result, verb = if (again) "Test" else if (machine == null) "Add" else "Save", canAccept = again || canSave) { fingerprint ->
            accepted = fingerprint
            if (again) test() else save()
          }
        }
      }
      Divider()
      Row(Modifier.fillMaxWidth().padding(horizontal = Space.l, vertical = Space.m), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
        Button(if (form.doing == MachinesScreen.Doing.Test) "Testing…" else "Test", test, enabled = idle && addressed && code.isNotBlank())
        Text(if (machine != null && code.isBlank()) "Testing needs the access code." else "", Modifier.weight(1f), style = Type.muted, maxLines = 1)
        Button("Cancel", close)
        Button(
          if (form.doing == MachinesScreen.Doing.Save) "Saving…" else "Save",
          save, kind = ButtonKind.Primary, enabled = canSave,
        )
      }
    }
  }
}

private enum class Outcome(val mark: String, val word: String) { Passed("✓", "passed"), Failed("✕", "failed"), Waived("!", "not verified, accepted anyway"), NotReached("–", "not reached") }

private class Stage(val name: String, val passed: Boolean, val waived: Boolean = false, val detail: String? = null)

/**
 * How far a test got. The first stage that did not pass is where it stopped, and says why.
 * [onAccept] goes on with a certificate from an unknown issuer, and [verb] says what that does.
 */
@Composable
private fun TestResult(test: MachineTest, verb: String, canAccept: Boolean, onAccept: (String) -> Unit) {
  val problem = test.problem
  val isIssuerUnknown = problem?.kind == StatusProblem.Kind.UNKNOWN_ISSUER
  val count = test.certificateCount
  val stages = listOfNotNull(
    Stage("Reachable", test.reachable),
    Stage("Secure connection", test.secure),
    Stage("Certificate matches the serial", test.certificateMatches == true),
    // Not looked at for a certificate that is already remembered, so then there is nothing to say.
    if (test.secure && test.issuerVerified == null) null else Stage(
      "Issued by a known Bambu authority", test.issuerVerified == true, waived = test.issuerVerified == false && !isIssuerUnknown,
      detail = test.issuer?.takeIf { test.issuerVerified != null }?.let { "Issued by $it. " + (if (count == 1) "1 certificate" else "$count certificates") + " presented." },
    ),
    Stage("Signed in", test.signedIn),
    Stage("Status received", test.state != null && problem == null),
  )
  // These two break the secure connection itself, but what they mean is about the certificate.
  val aboutCertificate = problem?.kind == StatusProblem.Kind.WRONG_PRINTER || problem?.kind == StatusProblem.Kind.CERTIFICATE_CHANGED
  val stopped = if (aboutCertificate) 2 else if (isIssuerUnknown) 3 else stages.indexOfFirst { !it.passed && !it.waived }
  val shape = RoundedCornerShape(Space.radius)
  Column(Modifier.fillMaxWidth().clip(shape).background(Ink.raised).border(1.dp, Ink.border, shape).padding(Space.m), verticalArrangement = Arrangement.spacedBy(6.dp)) {
    stages.forEachIndexed { index, stage ->
      val name = stage.name
      val outcome = if (index == stopped) Outcome.Failed else if (stage.passed) Outcome.Passed else if (stage.waived) Outcome.Waived else Outcome.NotReached
      val color = when (outcome) { Outcome.Passed -> Ink.ok; Outcome.Failed, Outcome.Waived -> Ink.warn; Outcome.NotReached -> Ink.subtle }
      Row(Modifier.semantics(mergeDescendants = true) { contentDescription = "$name: ${outcome.word}" }, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
        Text(outcome.mark, Modifier.width(14.dp), style = Type.body.copy(color = color))
        Text(name, style = Type.body.copy(color = if (outcome == Outcome.Passed) Ink.text else color))
      }
      stage.detail?.let { Text(it, Modifier.padding(start = 22.dp), style = Type.muted) }
      if (outcome == Outcome.Failed && problem != null) Text(problem.message, Modifier.padding(start = 22.dp), style = Type.body.copy(color = Ink.warn))
    }
    val fingerprint = test.fingerprint
    if (isIssuerUnknown && fingerprint != null) key(fingerprint) { UnknownIssuer(fingerprint, verb, canAccept) { onAccept(fingerprint) } }
    if (stopped < 0 && problem != null) Text(problem.message, style = Type.body.copy(color = Ink.warn))
    val state = test.state
    if (state != null && problem == null) {
      Divider()
      if (!test.fullReport) Text("The printer only gave partial reports, so some spools may be missing.", style = Type.body.copy(color = Ink.warn))
      Summary(state)
    }
  }
}

/** What an unknown issuer can mean, and the way past it: two presses, for this certificate only. */
@Composable
private fun UnknownIssuer(fingerprint: String, verb: String, enabled: Boolean, onAccept: () -> Unit) {
  var confirming by remember { mutableStateOf(false) }
  Divider()
  Text("The device at this address says it is the printer with this serial number, but nothing Printdesk knows of confirms it. It can be a newer printer model, or something else on your network pretending to be the printer.")
  Text("Its certificate's SHA-256:", style = Type.muted)
  Text(fingerprint, style = Type.mono)
  if (confirming) Text("Your access code will be sent to this unverified device. Only go on if you are sure it is your printer.", style = Type.body.copy(color = Ink.warn))
  Button(if (confirming) "Really send the access code?" else "$verb anyway", { if (confirming) onAccept() else confirming = true }, enabled = enabled)
}
