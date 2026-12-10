package io.github.keigotakishima.handyslicer.feature.slice

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Binder
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import io.github.keigotakishima.handyslicer.engine.SettingsSchema
import io.github.keigotakishima.handyslicer.engine.SliceJob
import io.github.keigotakishima.handyslicer.engine.SliceResult
import io.github.keigotakishima.handyslicer.engine.SlicerEngine
import org.json.JSONObject
import java.io.File

/**
 * Runs the slicer in its own process (":slicer", see the manifest) as a foreground service, so that
 * - slicing goes on while the app is in the background or the screen is locked, and
 * - a crash in the native slicer cannot take the app down with it.
 *
 * Progress and the result go to the app as broadcasts ([ACTION_STATUS]); the result is also
 * written to [resultFile] so the app can pick it up after being restarted.
 */
class SliceService : Service() {

    private var engine: SlicerEngine? = null
    private var worker: Thread? = null
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder = Binder() // lets the app notice if this process dies

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL_PROGRESS, "スライスの進行状況", NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(NotificationChannel(CHANNEL_DONE, "スライス完了", NotificationManager.IMPORTANCE_DEFAULT))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> start(File(intent.getStringExtra(EXTRA_JOB)!!), File(intent.getStringExtra(EXTRA_OUTPUT)!!))
            ACTION_CANCEL -> engine?.cancel()
            ACTION_SCHEMA -> writeSchema()
        }
        return START_NOT_STICKY
    }

    private fun start(jobFile: File, output: File) {
        if (worker?.isAlive == true) return
        ServiceCompat.startForeground(
            this, NOTIFICATION_PROGRESS, progressNotification(0, "準備中"),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
        )
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "HandySlicer:slice")
            .apply { acquire(3 * 60 * 60 * 1000L) }

        worker = Thread {
            val result = runCatching {
                val e = engine ?: SlicerEngine(workDir(this)).also { engine = it }
                var lastPercent = -1
                var lastStep = ""
                e.slice(SliceJob.readFrom(jobFile), output) { percent, step ->
                    if (percent != lastPercent || step != lastStep) {
                        lastPercent = percent; lastStep = step
                        getSystemService(NotificationManager::class.java)
                            .notify(NOTIFICATION_PROGRESS, progressNotification(percent, step))
                        sendBroadcast(statusIntent().putExtra(EXTRA_STATE, STATE_RUNNING)
                            .putExtra(EXTRA_PERCENT, percent).putExtra(EXTRA_STEP, step))
                    }
                }
            }.getOrElse { SliceResult.Failure(it.message ?: it.toString()) }
            finish(result)
        }.apply { start() }
    }

    /** Writes the slicer's option list for the settings screen (libslic3r wants a big stack). */
    private fun writeSchema() {
        Thread(null, {
            runCatching { SettingsSchema.writeCache(this) }
            if (worker?.isAlive != true) stopSelf()
        }, "config-schema", 64L shl 20).start()
    }

    private fun finish(result: SliceResult) {
        val json = when (result) {
            is SliceResult.Success -> JSONObject()
                .put("ok", true).put("gcode", result.gcode.absolutePath).put("layers", result.layers)
                .put("time", result.estimatedTime).put("filament_mm", result.filamentMm).put("filament_g", result.filamentG)
            is SliceResult.Failure -> JSONObject().put("ok", false).put("error", result.message).put("canceled", result.canceled)
        }
        resultFile(this).writeText(json.toString())
        sendBroadcast(statusIntent().putExtra(EXTRA_STATE, STATE_FINISHED))

        if (!(result is SliceResult.Failure && result.canceled)) {
            val text = when (result) {
                is SliceResult.Success -> "予想印刷時間 ${result.estimatedTime}"
                is SliceResult.Failure -> result.message
            }
            val title = if (result is SliceResult.Success) "スライスが完了しました" else "スライスできませんでした"
            getSystemService(NotificationManager::class.java).notify(
                NOTIFICATION_DONE,
                NotificationCompat.Builder(this, CHANNEL_DONE)
                    .setSmallIcon(android.R.drawable.stat_sys_download_done)
                    .setContentTitle(title)
                    .setContentText(text)
                    .setContentIntent(openAppIntent())
                    .setAutoCancel(true)
                    .build(),
            )
        }
        wakeLock?.takeIf { it.isHeld }?.release()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun progressNotification(percent: Int, step: String): Notification =
        NotificationCompat.Builder(this, CHANNEL_PROGRESS)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("スライス中 $percent%")
            .setContentText(step)
            .setProgress(100, percent, false)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openAppIntent())
            .addAction(0, "中止", PendingIntent.getService(
                this, 1, Intent(this, SliceService::class.java).setAction(ACTION_CANCEL),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            ))
            .build()

    private fun openAppIntent(): PendingIntent? =
        packageManager.getLaunchIntentForPackage(packageName)?.let {
            PendingIntent.getActivity(this, 0, it.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }

    private fun statusIntent() = Intent(ACTION_STATUS).setPackage(packageName)

    override fun onDestroy() {
        wakeLock?.takeIf { it.isHeld }?.release()
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "io.github.keigotakishima.handyslicer.slice.START"
        const val ACTION_CANCEL = "io.github.keigotakishima.handyslicer.slice.CANCEL"
        const val ACTION_SCHEMA = "io.github.keigotakishima.handyslicer.slice.SCHEMA"
        const val ACTION_STATUS = "io.github.keigotakishima.handyslicer.slice.STATUS"
        const val EXTRA_JOB = "job"
        const val EXTRA_OUTPUT = "output"
        const val EXTRA_STATE = "state"
        const val EXTRA_PERCENT = "percent"
        const val EXTRA_STEP = "step"
        const val STATE_RUNNING = "running"
        const val STATE_FINISHED = "finished"

        /** Name of the process the service runs in (manifest: android:process=":slicer"). */
        fun processName(context: Context) = "${context.packageName}:slicer"

        private const val CHANNEL_PROGRESS = "slice_progress"
        private const val CHANNEL_DONE = "slice_done"
        private const val NOTIFICATION_PROGRESS = 1001
        private const val NOTIFICATION_DONE = 1002

        fun workDir(context: Context) = File(context.cacheDir, "slice").apply { mkdirs() }
        fun resultFile(context: Context) = File(workDir(context), "result.json")
    }
}
