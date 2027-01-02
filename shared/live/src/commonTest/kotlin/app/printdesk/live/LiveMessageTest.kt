package app.printdesk.live

import app.printdesk.status.MachineStatus
import app.printdesk.status.StatusProblem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class LiveMessageTest {

  /** The words other clients depend on. Changing one breaks them. */
  @Test
  fun messagesAreWrittenAsDocumented() {
    val expected = mapOf(
      LiveMessage.Hello(5) to """{"type":"hello","serverTimeEpochMillis":5,"protocol":1}""",
      LiveMessage.JobChanged("j", "p") to """{"type":"jobChanged","jobId":"j","projectId":"p","deleted":false}""",
      LiveMessage.ProjectsChanged to """{"type":"projectsChanged"}""",
      LiveMessage.ProjectChanged("p", deleted = true) to """{"type":"projectChanged","projectId":"p","deleted":true}""",
      LiveMessage.MachinesChanged to """{"type":"machinesChanged"}""",
      LiveMessage.SettingsChanged to """{"type":"settingsChanged"}""",
      LiveMessage.MachineStatusChanged(MachineStatus("m", "Left", 5, null, StatusProblem(StatusProblem.Kind.UNREACHABLE, "Off."), lastHeardAtEpochMillis = 4)) to
        """{"type":"machineStatus","status":{"machineId":"m","machineName":"Left","readAtEpochMillis":5,"state":null,"problem":{"kind":"UNREACHABLE","message":"Off."},"printCode":null,"lastHeardAtEpochMillis":4}}""",
      LiveMessage.Notification("n", NotificationKind.JOB_FINISHED, "j", "Shop", "p", null, null, null, null, "All prints are done.", 5) to
        """{"type":"notification","id":"n","kind":"JOB_FINISHED","jobId":"j","jobName":"Shop","projectId":"p","printId":null,"plateName":null,"copy":null,"machineName":null,"message":"All prints are done.","atEpochMillis":5}""",
    )
    for ((message, text) in expected) {
      assertEquals(text, LiveMessage.encode(message))
      assertEquals(message, LiveMessage.decode(text))
    }
  }

  @Test
  fun whatANewerServerAddsIsPassedOver() {
    assertNull(LiveMessage.decode("""{"type":"somethingNew","a":1}"""))
    assertNull(LiveMessage.decode("not json"))
    // A kind of news that came later, as SLICE_FAILED is to apps from before it.
    assertNull(LiveMessage.decode("""{"type":"notification","id":"n","kind":"SOMETHING_NEW","jobId":"j","jobName":"Shop","projectId":"p","printId":null,"plateName":null,"copy":null,"machineName":null,"message":"New.","atEpochMillis":5}"""))
    assertEquals(LiveMessage.ProjectChanged("p"), LiveMessage.decode("""{"type":"projectChanged","projectId":"p","extra":[1]}"""))
  }
}
