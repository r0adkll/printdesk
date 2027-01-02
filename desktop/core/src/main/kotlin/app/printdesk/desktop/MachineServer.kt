package app.printdesk.desktop

import app.printdesk.model.MachinePrint
import app.printdesk.status.LanSending
import app.printdesk.status.Machine
import app.printdesk.status.MachineStatus
import app.printdesk.status.MachineTest
import app.printdesk.status.Machines
import app.printdesk.status.SaveMachine
import app.printdesk.status.TestMachine

/** The machine was not saved, because its status could not be read. [test] says how far that got. */
class MachineUnread(message: String, val test: MachineTest) : ServerRefusal(502, message)

/**
 * The part of the server that keeps machines (D96). The real one speaks HTTP; tests use a fake.
 * Reading, testing and saving have the server connect to a machine, which can take it some seconds.
 */
interface MachineServer {
  /** The machines there are, without contacting any. Null when the server is too old to have machines. */
  fun machines(): Machines?
  /** The last few prints that were done or stopped on each machine, newest first. Null when the server is too old to say. */
  fun endedPrints(): List<MachinePrint>? = null
  /** Has the server read one machine now. One that cannot be read is an answer, not a [ServerRefusal]. */
  fun machineStatus(id: String): MachineStatus
  /** Tries a connection and stores nothing. */
  fun testMachine(machine: TestMachine): MachineTest
  /**
   * Adds a machine, or changes the one with [id]. Throws [MachineUnread] when it could not be read,
   * and a [ServerRefusal] of 409 when the stored access code can no longer be used.
   */
  fun saveMachine(id: String?, machine: SaveMachine): Machine
  fun deleteMachine(id: String)
  /** Whether the server may send prints straight to a machine, and whether the machine would take them (D116). Asks the machine nothing. Null when the server is too old to send any. */
  fun lanSending(id: String): LanSending? = null
  fun switchLanSending(id: String, on: Boolean): LanSending = throw ServerRefusal(404, "this server cannot send prints")
}
