package com.hbcao.rcode.platform

import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Build
import android.util.Log
import android.widget.Toast
import com.hbcao.rcode.R
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Debug-only crash log writer (no adb required).
 *
 * On a device without a debug bridge (for example Android 7 without wireless
 * debugging) there is no way to read `logcat`, so a crash during manual testing
 * would otherwise leave no trace. Installing this handler writes the uncaught
 * exception to the app's external files directory, which a file manager or Termux
 * can read:
 *
 * ```
 * /sdcard/Android/data/<package>/files/crashes/crash-<timestamp>.txt
 * ```
 *
 * It is intentionally limited to debuggable builds; release builds keep the
 * platform default handler and never write files. Native crashes (SIGSEGV in Rust
 * or JNA) never reach this handler.
 */
object CrashLog {
    /** Directory name under `getExternalFilesDir` / `filesDir`. */
    private const val DIRECTORY = "crashes"

    /** Newest reports kept; older ones are deleted when a new crash is written. */
    private const val KEEP = 5

    private const val LOG_TAG = "rcode-crash"
    private const val MARKER = "last-seen"

    /**
     * Installs the handler in debuggable builds and tells the user where the newest
     * report is, so a crash can be collected without adb.
     */
    fun install(context: Context) {
        if (!isDebuggable(context)) return
        val app = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching { write(app, thread, error) }
            previous?.uncaughtException(thread, error)
        }
        runCatching { announceNewest(context, app) }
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
        val file = File(directory, "crash-$stamp.txt")
        val timestamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS Z", Locale.US).format(Date())
        file.writeText(
            format(
                threadName = thread.name,
                error = error,
                timestamp = timestamp,
                device = "${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})",
            ),
            Charsets.UTF_8,
        )
        Log.e(LOG_TAG, "crash written to ${file.absolutePath}", error)
        prune(directory)
    }

    /** Tells the user the path of an unseen report on the next launch. */
    private fun announceNewest(
        context: Context,
        app: Context,
    ) {
        val directory = crashDirectory(app, create = false) ?: return
        val newest = directory.listFiles { file -> file.name.startsWith("crash-") }?.maxByOrNull { it.lastModified() } ?: return
        val marker = File(directory, MARKER)
        if (marker.takeIf { it.isFile }?.readText() == newest.name) return
        marker.writeText(newest.name)
        Toast
            .makeText(
                context,
                context.getString(R.string.editor_last_crash_log, newest.absolutePath),
                Toast.LENGTH_LONG,
            ).show()
    }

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
            directory.listFiles { file -> file.name.startsWith("crash-") }?.sortedBy { it.lastModified() }
                ?: return
        reports.dropLast(KEEP).forEach { stale -> stale.delete() }
    }

    private fun isDebuggable(context: Context): Boolean = (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
}
