package dev.acaballero.limitchime

import android.content.Context
import java.io.File
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.Executors

/** Local, opt-in diagnostics. Entries deliberately omit coordinates, API keys, and road IDs. */
internal object DiagnosticLog {
    const val ENABLED_KEY = "diagnostic_logs_enabled"
    private const val DIRECTORY = "diagnostic-logs"
    private const val FILE_NAME = "limitchime.log"
    private const val FILE_LIMIT_BYTES = 1024L * 1024L
    private const val FILE_COUNT = 4
    private val dateFormat = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSXXX")
    private val writer = Executors.newSingleThreadExecutor { task ->
        Thread(task, "limitchime-logs").apply { isDaemon = true }
    }

    fun enabled(context: Context): Boolean = context.applicationContext
        .getSharedPreferences(DriveService.PREFS, Context.MODE_PRIVATE)
        .getBoolean(ENABLED_KEY, false)

    fun setEnabled(context: Context, enabled: Boolean) {
        val app = context.applicationContext
        if (!enabled) record(app, "diagnostics.disabled")
        app.getSharedPreferences(DriveService.PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(ENABLED_KEY, enabled).commit()
        if (enabled) record(app, "diagnostics.enabled")
    }

    fun record(context: Context, message: String) {
        val app = context.applicationContext
        if (!enabled(app)) return
        val safeMessage = message.replace(Regex("[\\r\\n\\t]"), " ").take(360)
        writer.execute {
            runCatching {
                val directory = File(app.noBackupFilesDir, DIRECTORY)
                if (!directory.exists() && !directory.mkdirs()) return@runCatching
                val file = File(directory, FILE_NAME)
                val line = "${OffsetDateTime.now().format(dateFormat)} $safeMessage\n"
                    .toByteArray(StandardCharsets.UTF_8)
                if (file.length() + line.size > FILE_LIMIT_BYTES) rotate(directory)
                file.appendBytes(line)
            }
        }
    }

    fun hasLogs(context: Context): Boolean = logFiles(context.applicationContext)
        .any { it.isFile && it.length() > 0L }

    /** Copies retained entries to a user-selected document; the caller owns the destination. */
    fun export(context: Context, output: OutputStream) {
        // Drain queued writes first, so export includes the most recent GPS and sound events.
        writer.submit {}.get()
        output.bufferedWriter(StandardCharsets.UTF_8).use { out ->
            val files = logFiles(context.applicationContext).filter { it.isFile && it.length() > 0L }.asReversed()
            if (files.isEmpty()) out.appendLine("No hay registros guardados.")
            for (file in files) file.inputStream().bufferedReader(StandardCharsets.UTF_8).useLines { lines ->
                lines.forEach(out::appendLine)
            }
        }
    }

    private fun logFiles(context: Context): List<File> {
        val directory = File(context.noBackupFilesDir, DIRECTORY)
        return (0 until FILE_COUNT).map { index ->
            File(directory, if (index == 0) FILE_NAME else "$FILE_NAME.$index")
        }
    }

    private fun rotate(directory: File) {
        for (index in FILE_COUNT - 1 downTo 1) {
            val source = File(directory, if (index == 1) FILE_NAME else "$FILE_NAME.${index - 1}")
            val destination = File(directory, "$FILE_NAME.$index")
            if (destination.exists()) destination.delete()
            if (source.exists()) source.renameTo(destination)
        }
    }
}
