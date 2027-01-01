package app.printdesk.desktop.app

import com.sun.jna.Callback
import com.sun.jna.Function
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.NativeLibrary
import com.sun.jna.Pointer
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/**
 * Notifications through the Mac's own notification centre (D110), so that they carry the app's name
 * and icon and are governed by its entry in System Settings. Java has no way to do this without an
 * icon in the menu bar, so the system's `UserNotifications` framework is called directly.
 *
 * It works only from the packaged app: the system tells apps apart by their bundle, and stops a
 * process that asks without one. [create] answers null there.
 */
internal class MacNotifier private constructor(private val options: Long) : Notifier {
  private val objc = NativeLibrary.getInstance("objc")
  private val send = objc.getFunction("objc_msgSend")
  /** Kept, since the system calls back into these for as long as the app runs. */
  private val kept = mutableListOf<Any>()
  private val center: Pointer
  /** What the system said when it did not let the app notify, for trying it out. */
  @Volatile internal var refusal: String? = null
    private set
  @Volatile private var opened: (String) -> Unit = {}

  init {
    NativeLibrary.getInstance(FRAMEWORK)
    center = call(type("UNUserNotificationCenter"), "currentNotificationCenter")!!
    call(center, "setDelegate:", delegate())
  }

  override fun onOpen(open: (jobId: String) -> Unit) {
    opened = open
  }

  /** Asks the system, which asks the person the first time only. That may take as long as they like. */
  override fun allowed(): Boolean {
    val answer = CompletableFuture<Boolean>()
    val block = block(object : Callback { @Suppress("unused") fun callback(self: Pointer, granted: Byte, error: Pointer?) {
        refusal = error?.let { call(call(it, "description"), "UTF8String")?.getString(0, "UTF-8") }
        answer.complete(granted.toInt() != 0)
      }
    })
    call(center, "requestAuthorizationWithOptions:completionHandler:", options, block)
    return answer.get()
  }

  override fun show(note: Note) = pooled {
    val content = call(call(type("UNMutableNotificationContent"), "alloc"), "init")!!
    call(content, "setTitle:", text(note.title))
    call(content, "setBody:", text(note.body))
    // Groups what is about one job, and says which when it is pressed.
    call(content, "setThreadIdentifier:", text(note.jobId))
    call(content, "setSound:", call(type("UNNotificationSound"), "defaultSound"))
    val request = call(type("UNNotificationRequest"), "requestWithIdentifier:content:trigger:", text(note.id), content, null)
    call(center, "addNotificationRequest:withCompletionHandler:", request, null)
    call(content, "release")
  }

  /** What the centre has of this app's, for trying it out. */
  internal fun delivered(): Int {
    val answer = CompletableFuture<Int>()
    val block = block(object : Callback { @Suppress("unused") fun callback(self: Pointer, all: Pointer) { answer.complete(Pointer.nativeValue(call(all, "count")).toInt()) } })
    call(center, "getDeliveredNotificationsWithCompletionHandler:", block)
    return answer.get(10, TimeUnit.SECONDS)
  }

  /** Has notifications shown while the app is in front too, and hears of one being pressed. */
  private fun delegate(): Pointer {
    val made = objc.getFunction("objc_allocateClassPair").invokePointer(arrayOf(type("NSObject"), "PrintdeskNotifications", 0L))
    fun method(name: String, types: String, body: Callback) {
      kept += body
      objc.getFunction("class_addMethod").invokeInt(arrayOf(made, selector(name), body, types))
    }
    method("userNotificationCenter:willPresentNotification:withCompletionHandler:", "v@:@@@?", object : Callback {
      @Suppress("unused") fun callback(self: Pointer, command: Pointer, center: Pointer, notification: Pointer, done: Pointer) = run(done, SHOW)
    })
    method("userNotificationCenter:didReceiveNotificationResponse:withCompletionHandler:", "v@:@@@?", object : Callback {
      @Suppress("unused") fun callback(self: Pointer, command: Pointer, center: Pointer, response: Pointer, done: Pointer) {
        runCatching {
          val content = call(call(call(response, "notification"), "request"), "content")
          call(call(content, "threadIdentifier"), "UTF8String")?.getString(0, "UTF-8")?.let(opened)
        }
        run(done)
      }
    })
    objc.getFunction("objc_registerClassPair").invokeVoid(arrayOf(made))
    return call(call(made, "alloc"), "init")!!
  }

  private fun type(name: String): Pointer = objc.getFunction("objc_getClass").invokePointer(arrayOf(name))
  private fun selector(name: String): Pointer = objc.getFunction("sel_registerName").invokePointer(arrayOf(name))
  private fun call(on: Pointer?, name: String, vararg with: Any?): Pointer? = send.invokePointer(arrayOf(on, selector(name), *with))
  private fun text(of: String): Pointer? = call(type("NSString"), "stringWithUTF8String:", Memory(of.toByteArray().size + 1L).apply { setString(0, of, "UTF-8") })

  private fun pooled(work: () -> Unit) {
    val pool = objc.getFunction("objc_autoreleasePoolPush").invokePointer(emptyArray())
    try { work() } finally { objc.getFunction("objc_autoreleasePoolPop").invokeVoid(arrayOf(pool)) }
  }

  /** Calls a block the system handed over, which is a structure with its function in the third place. */
  private fun run(block: Pointer, vararg with: Any) = Function.getFunction(block.getPointer(INVOKE)).invokeVoid(arrayOf(block, *with))

  /** Makes a block of [body], in the form of one that refers to nothing and so is never copied or freed. */
  private fun block(body: Callback): Pointer {
    val about = Memory(16).apply { setLong(0, 0); setLong(8, 32) }
    val block = Memory(32).apply {
      setPointer(0, NativeLibrary.getInstance("System").getGlobalVariableAddress("_NSConcreteGlobalBlock"))
      setInt(8, 1 shl 28)
      setInt(12, 0)
      setPointer(INVOKE, com.sun.jna.CallbackReference.getFunctionPointer(body))
      setPointer(24, about)
    }
    synchronized(kept) { kept.addAll(listOf(body, about, block)) }
    return block
  }

  companion object {
    private const val FRAMEWORK = "/System/Library/Frameworks/UserNotifications.framework/UserNotifications"
    private const val INVOKE = 16L
    /** A banner, a place in the list, and the sound. */
    private const val SHOW = 16L or 8L or 2L
    private const val SOUND_AND_ALERT = 2L or 4L
    /** Delivers to the list only, and without asking. For trying it out. */
    internal const val PROVISIONAL = 64L

    /** Null anywhere but in a packaged app on a Mac, or when the system will not have it. */
    fun create(): MacNotifier? = create(SOUND_AND_ALERT)

    internal fun create(options: Long): MacNotifier? {
      if (!System.getProperty("os.name").orEmpty().startsWith("Mac") || Native.POINTER_SIZE != 8) return null
      // The packaged app's launcher sets this to itself.
      if (".app/Contents/MacOS/" !in System.getProperty("jpackage.app-path").orEmpty()) return null
      return runCatching { MacNotifier(options) }.getOrNull()
    }
  }
}
