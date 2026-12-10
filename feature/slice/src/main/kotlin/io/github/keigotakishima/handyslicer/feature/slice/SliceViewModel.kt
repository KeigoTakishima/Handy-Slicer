package io.github.keigotakishima.handyslicer.feature.slice

import android.app.ActivityManager
import android.app.Application
import android.app.ApplicationExitInfo
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.ServiceConnection
import android.os.IBinder
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.keigotakishima.handyslicer.core.model.PrinterProfile
import io.github.keigotakishima.handyslicer.core.model.Scene
import io.github.keigotakishima.handyslicer.render.Toolpaths
import io.github.keigotakishima.handyslicer.engine.SliceJob
import io.github.keigotakishima.handyslicer.engine.SliceResult
import io.github.keigotakishima.handyslicer.engine.SettingsSchema
import io.github.keigotakishima.handyslicer.engine.SlicerProfiles
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** The preview screen: toolpaths of the last slice (null while they are being read). */
data class PreviewUi(
    val printer: PrinterProfile,
    val result: SliceResult.Success,
    val toolpaths: Toolpaths? = null,
    val error: String? = null,
)

sealed interface SliceUiState {
    data object Idle : SliceUiState
    data class Running(val percent: Int, val step: String, val visible: Boolean = true) : SliceUiState
    /** [estimate]: the print time with the calibration before it (null if the G-code does not tell). */
    data class Done(val result: SliceResult.Success, val seconds: Double?, val estimate: PrintEstimate? = null) : SliceUiState
    /** [report] is a crash report the user can share (null for ordinary errors). */
    data class Error(val message: String, val report: List<File> = emptyList()) : SliceUiState
}

/**
 * Starts slices in [SliceService] (a separate process) and follows them: progress, result,
 * and — if the slicer process dies — why it died.
 */
class SliceViewModel(private val app: Application) : AndroidViewModel(app) {

    private val _state = MutableStateFlow<SliceUiState>(SliceUiState.Idle)
    val state: StateFlow<SliceUiState> = _state

    private val _preview = MutableStateFlow<PreviewUi?>(null)
    val preview: StateFlow<PreviewUi?> = _preview

    private val workDir = SliceService.workDir(app)
    private val prefs = app.getSharedPreferences("slice", Context.MODE_PRIVATE)
    private var startedAt = 0L
    private var bound = false

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.getStringExtra(SliceService.EXTRA_STATE)) {
                SliceService.STATE_RUNNING -> {
                    val visible = (_state.value as? SliceUiState.Running)?.visible ?: true
                    _state.value = SliceUiState.Running(
                        intent.getIntExtra(SliceService.EXTRA_PERCENT, 0),
                        intent.getStringExtra(SliceService.EXTRA_STEP).orEmpty(),
                        visible,
                    )
                }
                SliceService.STATE_FINISHED -> loadResult()
            }
        }
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) = Unit

        override fun onServiceDisconnected(name: ComponentName?) {
            // The slicer process died. If it had finished, the result file is there; otherwise it crashed.
            viewModelScope.launch {
                delay(500)
                if (_state.value is SliceUiState.Running && !loadResult()) reportCrash()
            }
        }
    }

    init {
        ContextCompat.registerReceiver(app, receiver, IntentFilter(SliceService.ACTION_STATUS), ContextCompat.RECEIVER_NOT_EXPORTED)
        // A slice may have finished (or still be running) while the app was closed.
        if (!loadResult()) {
            bound = app.bindService(Intent(app, SliceService::class.java), connection, 0)
        }
    }

    /** Bambu system profiles for [printerId], or null when the printer has none yet. */
    fun profiles(printerId: String): SlicerProfiles? = SlicerProfiles.load(app, printerId)

    /** The process / filament last used on [printerId] (or the printer's defaults). */
    fun lastSelection(printerId: String): Pair<String, String> {
        val p = profiles(printerId)
        return (prefs.getString("$printerId.process", null) ?: p?.defaultProcess.orEmpty()) to
            (prefs.getString("$printerId.filament", null) ?: p?.defaultFilament.orEmpty())
    }

    val presets = PresetStore(app)

    /** Every slicer setting with its layout; null while loading (or if the engine could not give it). */
    val schema = MutableStateFlow<SettingsSchema?>(null)
    var schemaError: String? = null
        private set

    private var schemaLoading = false

    /** Starts loading [schema] (when the settings screen opens; the app never loads the engine itself). */
    fun loadSchema() {
        if (schema.value != null || schemaLoading) return
        schemaLoading = true
        schemaError = null
        viewModelScope.launch(Dispatchers.IO) {
            schema.value = runCatching { SettingsSchema.load(app, ::requestSchema) }
                .onFailure { schemaError = it.message ?: it.toString() }
                .getOrNull()
            schemaLoading = false
        }
    }

    private fun requestSchema() {
        app.startService(Intent(app, SliceService::class.java).setAction(SliceService.ACTION_SCHEMA))
    }

    /**
     * Slices with the printer's Bambu profiles [process] / [filament] and the user's setting changes
     * [overrides] (libslic3r keys), which are remembered for next time.
     */
    fun slice(scene: Scene, process: String, filament: String, overrides: Map<String, String> = emptyMap()) {
        if (_state.value is SliceUiState.Running) {
            slice(scene, emptyMap(), emptyList()) // just shows the running slice again
            return
        }
        presets.setLastOverrides(scene.printer.id, overrides)
        val profiles = profiles(scene.printer.id)
        if (profiles == null) {
            slice(scene, DEFAULT_SETTINGS + BASE_OVERRIDES + overrides, emptyList())
            return
        }
        prefs.edit().putString("${scene.printer.id}.process", process)
            .putString("${scene.printer.id}.filament", filament).apply()
        val (jsons, names) = profiles.select(process, filament)
        slice(scene, names + BASE_OVERRIDES + overrides, jsons) { settings ->
            // Per-extruder lists: the editor sets one value; repeat it for every entry the profile has.
            val schema = SettingsSchema.load(app, ::requestSchema)
            settings.mapValues { (key, value) ->
                val def = schema.options[key]
                if (def == null || !def.vector || key !in overrides) value
                else SettingsSchema.listValue(value, profiles.listSize(process, filament, key) ?: 1, def.type)
            }
        }
    }

    /** Opens the preview of the finished slice. */
    fun openPreview() {
        val done = _state.value as? SliceUiState.Done ?: return
        val printer = PrinterProfile.ALL.firstOrNull { it.id == prefs.getString("lastPrinter", null) } ?: PrinterProfile.DEFAULT
        _preview.value = PreviewUi(printer, done.result)
        _state.value = SliceUiState.Idle
        // seen: do not offer it again at the next start (the G-code itself stays for the preview and printing)
        resultFile().delete()
        viewModelScope.launch {
            val parsed = withContext(Dispatchers.Default) { runCatching { Toolpaths.parse(done.result.gcode) } }
            _preview.value = _preview.value?.copy(
                toolpaths = parsed.getOrNull(),
                error = parsed.exceptionOrNull()?.let { it.message ?: it.toString() },
            )
        }
    }

    fun closePreview() {
        _preview.value = null
    }

    private fun slice(
        scene: Scene,
        settings: Map<String, String>,
        profileJsons: List<String>,
        finish: (Map<String, String>) -> Map<String, String> = { it },
    ) {
        val current = _state.value
        if (current is SliceUiState.Running) {
            _state.value = current.copy(visible = true)
            return
        }
        _state.value = SliceUiState.Running(0, "準備中")
        prefs.edit().putString("lastPrinter", scene.printer.id).apply()
        startedAt = System.currentTimeMillis()
        viewModelScope.launch {
            val jobFile = File(workDir, "job.bin")
            val output = File(workDir, "plate_1.gcode")
            withContext(Dispatchers.IO) {
                resultFile().delete()
                File(workDir, "native-crash.txt").delete()
                SliceJob.from(scene, finish(settings), profileJsons).writeTo(jobFile)
            }
            val intent = Intent(app, SliceService::class.java)
                .setAction(SliceService.ACTION_START)
                .putExtra(SliceService.EXTRA_JOB, jobFile.absolutePath)
                .putExtra(SliceService.EXTRA_OUTPUT, output.absolutePath)
            ContextCompat.startForegroundService(app, intent)
            if (bound) app.unbindService(connection)
            bound = app.bindService(Intent(app, SliceService::class.java), connection, Context.BIND_AUTO_CREATE)
        }
    }

    fun cancel() {
        app.startService(Intent(app, SliceService::class.java).setAction(SliceService.ACTION_CANCEL))
    }

    /** Hides the dialog. A running slice keeps going (its progress stays in the notification). */
    fun dismiss() {
        when (val s = _state.value) {
            is SliceUiState.Running -> _state.value = s.copy(visible = false)
            else -> {
                resultFile().delete()
                _state.value = SliceUiState.Idle
            }
        }
    }

    private fun resultFile() = SliceService.resultFile(app)

    /** Shows the result written by the service, if any. */
    private fun loadResult(): Boolean {
        val f = resultFile()
        if (!f.exists()) return false
        val json = runCatching { JSONObject(f.readText()) }.getOrNull()
        // unreadable, or its G-code is gone: nothing to offer
        if (json == null || (json.optBoolean("ok") && !File(json.optString("gcode")).exists())) {
            f.delete()
            return false
        }
        val seconds = if (startedAt > 0) (f.lastModified() - startedAt) / 1000.0 else null
        val gcode = File(json.optString("gcode"))
        // Bambu Studio's time plus the calibration it does not count
        val estimate = if (json.optBoolean("ok")) {
            PrintEstimate.of(app, gcode, prefs.getString("lastPrinter", null) ?: PrinterProfile.DEFAULT.id)
        } else null
        _state.value = when {
            json.optBoolean("ok") -> SliceUiState.Done(
                SliceResult.Success(
                    gcode = gcode,
                    layers = json.optInt("layers"),
                    estimatedTime = estimate?.let { PrintEstimate.text(it.total) } ?: json.optString("time"),
                    filamentMm = json.optDouble("filament_mm"),
                    filamentG = json.optDouble("filament_g"),
                ),
                seconds,
                estimate,
            )
            json.optBoolean("canceled") -> { f.delete(); SliceUiState.Idle }
            else -> SliceUiState.Error(json.optString("error"))
        }
        return true
    }

    /** Looks up why the slicer process ended and saves it where the user can share it. */
    private suspend fun reportCrash() {
        val info = withContext(Dispatchers.IO) {
            val am = app.getSystemService(ActivityManager::class.java)
            var found: ApplicationExitInfo? = null
            for (attempt in 0 until 10) { // the record can lag behind the process death a little
                found = am.getHistoricalProcessExitReasons(app.packageName, 0, 20)
                    .firstOrNull { it.processName == SliceService.processName(app) && it.timestamp >= startedAt - 2000 }
                if (found != null) break
                delay(300)
            }
            found
        }
        val files = withContext(Dispatchers.IO) { writeCrashReport(info) }
        val why = when (info?.reason) {
            ApplicationExitInfo.REASON_CRASH_NATIVE -> "スライス処理がネイティブコードで異常終了しました。"
            ApplicationExitInfo.REASON_CRASH -> "スライス処理が異常終了しました。"
            ApplicationExitInfo.REASON_LOW_MEMORY -> "メモリー不足のため、スライス処理が Android に終了させられました。"
            ApplicationExitInfo.REASON_ANR -> "スライス処理が応答しなくなりました。"
            null -> "スライス処理が予期せず終了しました（理由は取得できませんでした）。"
            else -> "スライス処理が終了しました（理由コード ${info.reason}）。"
        }
        _state.value = SliceUiState.Error("$why\n「ログを共有」で解析用の情報を送れます。", files)
    }

    private fun writeCrashReport(info: ApplicationExitInfo?): List<File> {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val text = File(workDir, "crash-$stamp.txt")
        text.writeText(buildString {
            appendLine("Handy Slicer slicer-process crash report")
            appendLine("time: $stamp")
            appendLine("device: ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL} / Android ${android.os.Build.VERSION.RELEASE} (API ${android.os.Build.VERSION.SDK_INT})")
            appendLine("abi: ${android.os.Build.SUPPORTED_ABIS.joinToString()}")
            if (info == null) {
                appendLine("exit info: not found")
            } else {
                appendLine("reason: ${info.reason}  status: ${info.status}  importance: ${info.importance}")
                appendLine("description: ${info.description}")
                appendLine("pss: ${info.pss} KB  rss: ${info.rss} KB")
            }
            // Written by the engine's signal handler: where it crashed, as library+offset.
            val native = File(workDir, "native-crash.txt")
            if (native.exists() && native.lastModified() >= startedAt - 2000) {
                appendLine()
                appendLine("---- native ----")
                append(native.readText())
            }
        })
        val files = mutableListOf(text)
        // For native crashes this is the tombstone (protobuf) with the backtrace.
        runCatching {
            info?.traceInputStream?.use { input ->
                val tomb = File(workDir, "crash-$stamp.tombstone.pb")
                tomb.outputStream().use { input.copyTo(it) }
                files += tomb
            }
        }
        return files
    }

    override fun onCleared() {
        app.unregisterReceiver(receiver)
        if (bound) app.unbindService(connection)
        super.onCleared()
    }

    companion object {
        /** For printers without bundled profiles (H2D for now): plain 0.4 mm nozzle PLA settings. */
        val DEFAULT_SETTINGS = mapOf(
            "layer_height" to "0.2",
            "initial_layer_print_height" to "0.2",
            "nozzle_diameter" to "0.4",
            "sparse_infill_density" to "15%",
            "wall_loops" to "2",
        )
    }
}
