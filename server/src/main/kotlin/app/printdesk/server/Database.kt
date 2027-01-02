package app.printdesk.server

import app.cash.sqldelight.Query
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.ConnectionManager.Transaction
import app.cash.sqldelight.driver.jdbc.JdbcDriver
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import app.printdesk.server.db.PrintdeskDb
import java.io.File
import java.sql.Connection
import java.sql.DriverManager
import java.util.Properties
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import org.sqlite.SQLiteErrorCode
import org.sqlite.SQLiteException

/** Opens the database in [file], made or brought up to date first. Whoever has to wait for another that is writing does so for [patience] at most. */
fun openDatabase(file: File, patience: Duration = 10.seconds): SqlDriver {
  file.parentFile.mkdirs()
  val url = "jdbc:sqlite:${file.path}"
  val settings = Properties().apply {
    setProperty("foreign_keys", "true")
    setProperty("busy_timeout", "${patience.inWholeMilliseconds}")
  }
  JdbcSqliteDriver(url, settings, PrintdeskDb.Schema).close()
  return PatientDriver(url, settings)
}

/** Whether the database had no turn to give within the time there is for it. Trying later is then all it takes. */
val Throwable.isDatabaseBusy: Boolean get() = this is SQLiteException && resultCode.code and 0xff == SQLiteErrorCode.SQLITE_BUSY.code

/**
 * SQLDelight's driver for SQLite, but for one thing: a transaction asks for its turn to write as it
 * begins (D119). SQLDelight begins one without, and SQLite then turns it away at once, without waiting
 * at all, if it has read something and finds another writing when it wants to write itself. As requests,
 * the machines and the slicers all write, that came up to whoever was saving something.
 *
 * As in the original, each thread has a connection for as long as its transaction lasts, and anything
 * outside one has a connection to itself.
 */
private class PatientDriver(private val url: String, private val settings: Properties) : JdbcDriver() {
  private val transactions = ThreadLocal<Transaction>()

  override var transaction: Transaction?
    get() = transactions.get()
    set(value) {
      val before = transactions.get()
      if (value == null) transactions.remove() else transactions.set(value)
      if (value == null) before?.connection?.close()
    }

  override fun getConnection(): Connection = transaction?.connection ?: DriverManager.getConnection(url, settings)

  override fun closeConnection(connection: Connection) {
    if (transaction?.connection !== connection) connection.close()
  }

  override fun Connection.beginTransaction() {
    try {
      run("BEGIN IMMEDIATE")
    } catch (e: Exception) {
      // It is noted as begun by now. Left so, all this thread does from here on would be part of it and never be saved.
      transaction = null
      throw e
    }
  }

  override fun Connection.endTransaction() = run("COMMIT")
  override fun Connection.rollbackTransaction() = run("ROLLBACK")

  private fun Connection.run(sql: String) {
    createStatement().use { it.execute(sql) }
  }

  // Nobody asks to be told of changes: clients are, by the server itself (D108).
  override fun addListener(vararg queryKeys: String, listener: Query.Listener) = Unit
  override fun removeListener(vararg queryKeys: String, listener: Query.Listener) = Unit
  override fun notifyListeners(vararg queryKeys: String) = Unit
}
