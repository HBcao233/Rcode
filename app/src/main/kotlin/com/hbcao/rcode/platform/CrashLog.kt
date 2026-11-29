package com.hbcao.rcode.platform

import android.content.Context
import android.util.Log
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Writes uncaught exceptions to a file so they can be read without adb.
 *
 * On a device without a debug bridge (for example Android 7 without wireless
 * debugging) there is no way to read `logcat`, so a crash during testing would
 * otherwise leave no trace. The uncaught-exception handler writes the report to the
 * app's external files directory, which a file manager or Termux can read:
 *
 * ```
 * /sdcard/Android/data/<package>/files/crashes/crash-<timestamp>.txt
 * ```
 *
 * The next launch surfaces an unseen report in a dialog (`MainScreen`) with Copy and
 * Save as actions. Reports are written in every build type: a crash log is the only
 * diagnostic available on such devices. Native crashes (SIGSEGV inside Rust/JNA)
 * never reach this handler and still need `logcat`/root.
 */
object CrashLog {
    /** Directory name under `getExternalFilesDir` / `filesDir`. */
    private const val DIRECTORY = "crashes"

    /** Newest reports kept; older ones are deleted when a new crash is written. */
    private const val KEEP = 5

    private const val LOG_TAG = "rcode-crash"
    private const val MARKER = "last-seen"
    private const val PREFIX = "crash-"

    /** Name and text of an unseen crash report. */
    data class Report(
        val fileName: String,
        val text: String,
    )

    /** Installs the uncaught-exception handler; the previous handler still runs. */
    fun install(context: Context) {
        val app = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching { write(app, thread, error) }
            previous?.uncaughtException(thread, error)
        }
    }

    /**
     * Newest report the user has not seen yet, or `null`.
     *
     * The report is not marked seen here; [markSeen] is called when the dialog is
     * dismissed, so a crash while showing it keeps the report for the next launch.
     */
    fun pendingReport(context: Context): Report? {
        val directory = crashDirectory(context, create = false) ?: return null
        val newest = newestReport(directory) ?: return null
        val marker = File(directory, MARKER)
        if (marker.isFile && marker.readText() == newest.name) return null
        val text = runCatching { newest.readText() }.getOrNull() ?: return null
        return Report(fileName = newest.name, text = text)
    }

    /** Remembers [report] as shown so it is not surfaced again. */
    fun markSeen(
        context: Context,
        report: Report,
    ) {
        val directory = crashDirectory(context, create = true) ?: return
        runCatching { File(directory, MARKER).writeText(report.fileName) }
    }

    /** Formats a report; pure so the JVM tests can pin the layout. */
    internal fun format(
        threadName: String,
        error: Throwable,
        timestamp: String,
        device: String,
    ): String {
        val trace = StringWriter()
        PrintWriter(trace).use { error.printStackTrace(it) }
        return buildString {
            appendLine("time: $timestamp")
            appendLine("thread: $threadName")
            appendLine("device: $device")
            appendLine()
            append(trace)
        }
    }

    private fun write(
        context: Context,
        thread: Thread,
        error: Throwable,
    ) {
        val directory = crashDirectory(context, create = true) ?: return
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.US).format(Date())
        val file = File(directory, "$PREFIX$stamp.txt")
        val timestamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS Z", Locale.US).format(Date())
        file.writeText(
            format(
                threadName = thread.name,
                error = error,
                timestamp = timestamp,
                device =
                    android.os.Build.MANUFACTURER + " " +
                        android.os.Build.MODEL +
                        ", Android " +
                        android.os.Build.VERSION.RELEASE +
                        " (SDK " +
                        android.os.Build.VERSION.SDK_INT + ")",
            ),
            Charsets.UTF_8,
        )
        Log.e(LOG_TAG, "crash written to ${file.absolutePath}", error)
        prune(directory)
    }

    private fun newestReport(directory: File): File? =
        directory
            .listFiles { file -> file.name.startsWith(PREFIX) }
            ?.maxByOrNull { it.lastModified() }

    private fun crashDirectory(
        context: Context,
        create: Boolean,
    ): File? {
        val base = context.getExternalFilesDir(null) ?: context.filesDir
        val directory = File(base, DIRECTORY)
        if (create && !directory.isDirectory && !directory.mkdirs()) return null
        return directory.takeIf { it.isDirectory }
    }

    private fun prune(directory: File) {
        val reports =
            directory
                .listFiles { file -> file.name.startsWith(PREFIX) }
                ?.sortedBy { it.lastModified() }
                ?: return
        reports.dropLast(KEEP).forEach { stale -> stale.delete() }
    }
}
