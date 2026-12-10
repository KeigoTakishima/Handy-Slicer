package io.github.keigotakishima.handyslicer

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.content.Intent
import android.os.Build
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter

/**
 * Remembers why the app (main process) died last time, so the next start can show it and offer to share it:
 * Java exceptions from an uncaught-exception handler, native crashes from ApplicationExitInfo.
 */
object CrashLog {
    private fun file(context: Context) = File(context.filesDir, "app-crash.txt")

    fun install(context: Context) {
        val app = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            runCatching {
                val sw = StringWriter()
                e.printStackTrace(PrintWriter(sw))
                file(app).writeText("${header(app)}\nthread: ${thread.name}\n\n$sw")
            }
            previous?.uncaughtException(thread, e)
        }
    }

    /** Report of the last crash of the app's own process, once; null if it did not crash. */
    fun take(context: Context): String? {
        val f = file(context)
        val java = if (f.exists()) f.readText().also { f.delete() } else null
        if (java != null) return java
        val prefs = context.getSharedPreferences("crash", Context.MODE_PRIVATE)
        val am = context.getSystemService(ActivityManager::class.java)
        val last = runCatching { am.getHistoricalProcessExitReasons(context.packageName, 0, 5) }.getOrNull()
            ?.firstOrNull { it.processName == context.packageName } ?: return null
        if (last.timestamp <= prefs.getLong("seen", 0L)) return null
        prefs.edit().putLong("seen", last.timestamp).apply()
        if (last.reason != ApplicationExitInfo.REASON_CRASH_NATIVE && last.reason != ApplicationExitInfo.REASON_CRASH) return null
        val trace = runCatching { last.traceInputStream?.use { it.readBytes().decodeToString(throwOnInvalidSequence = false) } }.getOrNull()
        return buildString {
            append(header(context)).append('\n')
            append("reason=").append(last.reason).append(" status=").append(last.status)
            append(" desc=").append(last.description).append('\n')
            if (!trace.isNullOrEmpty()) append('\n').append(trace.take(60_000))
        }
    }

    fun share(context: Context, text: String) {
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
        context.startActivity(Intent.createChooser(send, "クラッシュ情報を共有"))
    }

    private fun header(context: Context): String {
        val v = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime }.getOrDefault(0L)
        return "Handy Slicer crash (build $v) ${Build.MANUFACTURER} ${Build.MODEL} Android ${Build.VERSION.RELEASE}"
    }
}
