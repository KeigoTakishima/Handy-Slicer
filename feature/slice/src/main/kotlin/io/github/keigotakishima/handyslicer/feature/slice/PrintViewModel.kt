package io.github.keigotakishima.handyslicer.feature.slice

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.keigotakishima.handyslicer.core.model.PrinterProfile
import io.github.keigotakishima.handyslicer.printer.BambuDiscovery
import io.github.keigotakishima.handyslicer.printer.BambuFtp
import io.github.keigotakishima.handyslicer.printer.BambuMqtt
import io.github.keigotakishima.handyslicer.printer.BambuPrinter
import io.github.keigotakishima.handyslicer.printer.DiscoveredPrinter
import io.github.keigotakishima.handyslicer.printer.Gcode3mf
import io.github.keigotakishima.handyslicer.engine.SliceResult
import io.github.keigotakishima.handyslicer.printer.PrinterStatus
import io.github.keigotakishima.handyslicer.printer.PrinterStore
import io.github.keigotakishima.handyslicer.render.Toolpaths
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipInputStream

sealed interface PrintStep {
    /** Choosing / adding a printer. */
    data object Choose : PrintStep
    data class Uploading(val percent: Int) : PrintStep
    data object Starting : PrintStep
    /** Waking the printer, sending again, waiting for it to start: what is being done. */
    data class Busy(val text: String) : PrintStep
    /** Following the print (the monitor screen). */
    data object Monitoring : PrintStep
    data class Failed(val message: String) : PrintStep
}

/** What the monitor shows: the printer's report and, in 3D, the print it is printing. */
data class MonitorUi(
    val printer: BambuPrinter? = null,
    val connecting: Boolean = false,
    val connected: Boolean = false,
    val status: PrinterStatus? = null,
    val connectionError: String? = null,
    /** The layers of the print ([job]), when known. */
    val toolpaths: Toolpaths? = null,
    /** The print [toolpaths] are of (file name without extension). */
    val job: String = "",
    val loading: Boolean = false,
    /** What is being done to get the print's layers, or why they could not be had. */
    val note: String = "",
    /** Bambu Studio's preparation time of the print (s, from its G-code; -1 unknown). */
    val studioPrepare: Int = -1,
    /** Preparation time Studio does not count, for this printer model (s; see [CalibrationTimes]). */
    val extra: Int = 0,
    /** Whether [extra] was measured on this model's prints (else a guess). */
    val extraMeasured: Boolean = false,
    /** When the print being followed started (phone clock, ms; 0 unknown). */
    val prepStart: Long = 0,
) {
    /** Heating up and calibrating: printing, the first layer not begun yet. */
    val preparing: Boolean get() = status?.let { it.busy && it.layer < 1 } ?: false

    /**
     * Time left (s): the printer's own count plus, while it prepares, the part of the calibration it (and Bambu
     * Studio) does not count, less what of it has gone by.
     */
    fun remainingSeconds(now: Long = System.currentTimeMillis()): Int {
        val s = status ?: return 0
        val base = s.remainingMinutes * 60
        if (!preparing) return base
        if (prepStart <= 0) return base + extra
        val elapsed = ((now - prepStart) / 1000).coerceAtLeast(0)
        val prep = (studioPrepare.coerceAtLeast(0) + extra).coerceAtLeast(1)
        val left = extra * (1.0 - elapsed.toDouble() / prep).coerceIn(0.0, 1.0)
        return base + left.toInt()
    }

    val profile: PrinterProfile
        get() = PrinterProfile.ALL.firstOrNull { it.id == printer?.appPrinterId } ?: PrinterProfile.DEFAULT

    /**
     * The layer printed last (layers up to it solid): -1 before the first, the last once finished;
     * null when the printer prints something else than [toolpaths].
     */
    fun shownLayer(): Int? {
        val tp = toolpaths ?: return null
        val s = status ?: return null
        val n = tp.layerCount
        if (n == 0) return null
        val printing = jobKey(s.fileName)
        if (printing.isNotEmpty() && job.isNotEmpty() && printing != job) return null
        val layer = if (s.totalLayers > 0 && s.totalLayers != n) {
            // counted a little differently by the printer: scale
            Math.round(s.layer.toDouble() * n / s.totalLayers).toInt()
        } else s.layer
        return when (s.state.uppercase()) {
            "FINISH" -> n - 1
            "RUNNING", "PAUSE", "FAILED" -> (layer - 1).coerceIn(-1, n - 1)
            else -> -1
        }
    }

    companion object {
        /** "/sdcard/handyslicer-1210.gcode" → "handyslicer-1210" (also .gcode.3mf / .3mf). */
        fun jobKey(name: String): String = name.substringAfterLast('/')
            .removeSuffix(".3mf").removeSuffix(".gcode").trim()
    }
}

/** Sends sliced G-code to a Bambu printer on the LAN (FTPS upload + MQTT print command) and follows it. */
class PrintViewModel(app: Application) : AndroidViewModel(app) {

    private val store = PrinterStore(app)

    private val _printers = MutableStateFlow(store.all())
    val printers: StateFlow<List<BambuPrinter>> = _printers

    private val _discovered = MutableStateFlow<List<DiscoveredPrinter>>(emptyList())
    val discovered: StateFlow<List<DiscoveredPrinter>> = _discovered

    private val _scanning = MutableStateFlow(false)
    val scanning: StateFlow<Boolean> = _scanning

    private val _step = MutableStateFlow<PrintStep>(PrintStep.Choose)
    val step: StateFlow<PrintStep> = _step

    private val _monitor = MutableStateFlow(MonitorUi())
    val monitor: StateFlow<MonitorUi> = _monitor

    val lastSerial: String? get() = store.lastSerial

    private var mqtt: BambuMqtt? = null
    private var job: Job? = null
    private var followJobs: List<Job> = emptyList()

    private val monitorDir get() = File(getApplication<Application>().filesDir, "monitor")

    fun save(printer: BambuPrinter) {
        store.save(printer)
        _printers.value = store.all()
    }

    /** Makes [serial] the printer used by default (printing, monitor). */
    fun select(serial: String) {
        store.select(serial)
        _printers.value = store.all()
    }

    fun remove(serial: String) {
        store.remove(serial)
        _printers.value = store.all()
    }

    fun scan() {
        if (_scanning.value) return
        _scanning.value = true
        _discovered.value = emptyList()
        viewModelScope.launch {
            runCatching {
                BambuDiscovery.scan(getApplication()) { p -> _discovered.value = _discovered.value + p }
            }
            _scanning.value = false
        }
    }

    /** Uploads [gcode] to [printer] and starts printing it; the monitor then shows [toolpaths] (its layers). */
    fun print(printer: BambuPrinter, result: SliceResult.Success, slicedFor: String, toolpaths: Toolpaths?) {
        if (job?.isActive == true) return
        store.save(printer)
        val gcode = result.gcode
        job = viewModelScope.launch {
            try {
                _step.value = PrintStep.Uploading(0)
                val stamp = SimpleDateFormat("MMdd-HHmmss", Locale.US).format(Date())
                val key = "handyslicer-$stamp"
                val remote = "$key.gcode.3mf"
                // packaged as Bambu Studio sends it (the A1 / A1 mini do not start a bare .gcode)
                val pack = File(getApplication<Application>().cacheDir, "send.gcode.3mf")
                val md5 = withContext(Dispatchers.IO) {
                    val model = printer.model.ifEmpty { Gcode3mf.modelCodeFor(slicedFor) }
                    Gcode3mf.write(gcode, pack, key, model, result.layers, result.filamentG, result.filamentMm / 1000.0)
                }
                // a dozing printer is woken first (and found answering)
                connect(printer) { _step.value = PrintStep.Busy(it) }
                // the file: tried again if the connection fails (Wi-Fi still waking up)
                var lastErr: Exception? = null
                for (k in 1..3) {
                    if (k > 1) _step.value = PrintStep.Busy("ファイルを送り直しています…（$k/3）")
                    try {
                        BambuFtp(printer).upload(pack, remote) { _step.value = PrintStep.Uploading(it) }
                        lastErr = null
                        break
                    } catch (e: Exception) {
                        if (e is kotlinx.coroutines.CancellationException || e.message?.contains("アクセスコード") == true) throw e
                        lastErr = e
                        delay(3000)
                    }
                }
                lastErr?.let { throw it }
                pack.delete()
                val prepare = withContext(Dispatchers.IO) { PrintEstimate.studioTimes(gcode)?.second ?: -1 }
                _monitor.update { it.copy(toolpaths = toolpaths, job = key, note = "", loading = false, studioPrepare = prepare) }
                // kept (also after the app is closed) for the monitor
                withContext(Dispatchers.IO) { runCatching { keep(gcode, key) } }
                delay(1500) // the printer sees the file
                // the print command, and the printer seen starting (sent again once if it seems to have missed it)
                var started = false
                for (k in 1..2) {
                    _step.value = PrintStep.Busy(if (k == 1) "印刷を開始しています…" else "印刷の開始をもう一度送っています…")
                    val m = mqtt?.takeIf { _monitor.value.connected } ?: connect(printer) { _step.value = PrintStep.Busy(it) }
                    val t0 = System.currentTimeMillis()
                    m.printProject(remote, key, md5)
                    var pushes = 0
                    while (System.currentTimeMillis() - t0 < 20_000) {
                        val s = m.status.value
                        if (s.busy && MonitorUi.jobKey(s.fileName) == key) { started = true; break }
                        // asked again now and then (a full status is heavy for the printer)
                        val due = if (pushes == 0) 5000 else 12_000
                        if (pushes < 2 && System.currentTimeMillis() - t0 > due) { m.pushAll(); pushes++ }
                        delay(1000)
                    }
                    if (started) break
                }
                if (!started) throw java.io.IOException(
                    "ファイルは送りましたが、印刷の開始を確認できませんでした。プリンターの画面を確かめてください（$remote）")
                _step.value = PrintStep.Monitoring
            } catch (e: Exception) {
                _step.value = PrintStep.Failed(describe(e))
            }
        }
    }

    /** Opens the monitor of [printer] (no new print). */
    fun monitor(printer: BambuPrinter) {
        store.save(printer)
        _step.value = PrintStep.Monitoring
        openMonitor(printer)
    }

    /** The monitor is shown: [printer] followed (connected if need be), its print's layers looked for. */
    fun openMonitor(printer: BambuPrinter? = null) {
        val p = printer ?: _monitor.value.printer
            ?: store.all().let { all -> all.firstOrNull { it.serial == store.lastSerial } ?: all.firstOrNull() }
        if (p == null) { _monitor.update { it.copy(printer = null) }; return }
        monitorTried = ""
        val m = _monitor.value
        if (m.printer?.serial == p.serial && (m.connected || m.connecting || job?.isActive == true)) { checkPrint(); return }
        reconnect(p)
    }

    /** Connects again (after the connection dropped, or to another printer). */
    fun reconnect(printer: BambuPrinter? = null) {
        val p = printer ?: _monitor.value.printer ?: return
        if (job?.isActive == true) return
        job = viewModelScope.launch {
            try { connect(p) } catch (e: Exception) {
                _monitor.update { it.copy(connecting = false, connected = false, connectionError = describe(e)) }
            }
        }
    }

    /**
     * Connects to [printer], woken if it dozes: asks for its status and waits for it; when nothing comes, the
     * connection is dropped and made again (a printer whose Wi-Fi sleeps misses the first tries), a little longer
     * each time. [stage] tells what is being done.
     */
    private suspend fun connect(printer: BambuPrinter, stage: (String) -> Unit = {}): BambuMqtt {
        followJobs.forEach { it.cancel() }
        mqtt?.close()
        mqtt = null
        val samePrinter = _monitor.value.printer?.serial == printer.serial
        val model = printer.appPrinterId ?: PrinterProfile.DEFAULT.id
        _monitor.update {
            it.copy(printer = printer, connecting = true, connected = false, connectionError = null,
                status = if (samePrinter) it.status else null,
                extra = calibration.extraSeconds(model), extraMeasured = calibration.measured(model))
        }
        val tries = 5
        var m: BambuMqtt? = null
        var lastErr: Exception? = null
        for (k in 1..tries) {
            val text = if (k == 1) "プリンターに接続中…" else "プリンターを起こしています…（$k/$tries）"
            stage(text)
            _monitor.update { it.copy(note = if (k == 1) it.note else text) }
            val c = BambuMqtt(printer)
            val t0 = System.currentTimeMillis()
            try {
                c.connect(5000 * k)
            } catch (e: Exception) {
                c.close()
                if (e is kotlinx.coroutines.CancellationException || e.message?.contains("アクセスコード") == true) throw e
                lastErr = e
                delay(1500)
                continue
            }
            val wait = 4000L + 2000L * k
            while (System.currentTimeMillis() - t0 < wait + 5000L * k && c.lastReportAt < t0) delay(200)
            if (c.lastReportAt >= t0) { m = c; break }
            c.close()
            delay(1500)
        }
        if (m == null) {
            _monitor.update { it.copy(connecting = false) }
            throw java.io.IOException("プリンターが応答しません。プリンターの画面をタッチして起こしてから、もう一度試してください" +
                (lastErr?.let { e -> "（${describe(e)}）" } ?: ""))
        }
        _monitor.update { it.copy(note = if (it.note.startsWith("プリンターを起こしています")) "" else it.note) }
        mqtt = m
        _monitor.update { it.copy(connecting = false, connected = true) }
        followJobs = listOf(
            viewModelScope.launch {
                m.status.collect { s -> _monitor.update { it.copy(status = s) }; trackPreparation(s); checkPrint() }
            },
            viewModelScope.launch {
                m.error.collect { err ->
                    if (err != null) _monitor.update {
                        // a refused command leaves the connection up
                        it.copy(connected = it.connected && !err.startsWith("プリンターとの接続が切れました"), connectionError = err)
                    }
                }
            },
        )
        return m
    }

    /** Homes the printer's axes; only when it is not printing. */
    fun home() {
        if (_monitor.value.status?.busy == true) return
        mqtt?.home()
    }

    fun pause() = mqtt?.pause()
    fun resume() = mqtt?.resume()
    fun stop() = mqtt?.stop()

    /** Leaves the print / monitor screens: disconnected, back to choosing a printer. */
    fun reset() {
        job?.cancel()
        fetchJob?.cancel()
        followJobs.forEach { it.cancel() }
        mqtt?.close()
        mqtt = null
        _monitor.update { it.copy(connecting = false, connected = false, connectionError = null, loading = false) }
        _step.value = PrintStep.Choose
    }

    // ---- the calibration time, measured ----

    private val calibration = CalibrationTimes(app)
    /** The print the preparation start is for (file | printer's start time). */
    private var prepKey = ""
    /** Whether the start of the preparation is known well enough to measure it. */
    private var prepReliable = false
    private var lastPreparing = false
    private var sawIdle = false

    /**
     * Follows the preparation of the print: when it started, and once the first layer begins, how long it took
     * (less Bambu Studio's preparation time: the part Studio does not count, remembered for this printer model).
     */
    private fun trackPreparation(s: PrinterStatus) {
        val now = System.currentTimeMillis()
        val preparing = s.busy && s.layer < 1
        if (!s.busy) sawIdle = true
        val key = MonitorUi.jobKey(s.fileName) + "|" + s.gcodeStartTime
        if (s.busy && key != prepKey) {
            prepKey = key
            // the printer's clock, if it is right (it may have none without the cloud)
            val t = s.gcodeStartTime * 1000
            val printerClock = t in (now - 6 * 3_600_000L)..(now + 60_000L)
            val start = when {
                printerClock -> t.coerceAtMost(now)
                preparing -> now
                else -> 0L
            }
            prepReliable = preparing && (printerClock || sawIdle)
            _monitor.update { it.copy(prepStart = start) }
        }
        if (lastPreparing && !preparing && s.state.equals("RUNNING", true) && s.layer >= 1 && prepReliable) {
            val st = _monitor.value
            if (st.prepStart > 0 && st.studioPrepare >= 0 && st.shownLayer() != null) {
                val model = st.printer?.appPrinterId ?: PrinterProfile.DEFAULT.id
                calibration.record(model, ((now - st.prepStart) / 1000).toInt() - st.studioPrepare)
                _monitor.update { it.copy(extra = calibration.extraSeconds(model), extraMeasured = calibration.measured(model)) }
            }
            prepReliable = false
        }
        lastPreparing = preparing
    }

    // ---- the print's layers ----

    private var monitorTried = ""
    private var fetchJob: Job? = null

    /**
     * The printer prints something the monitor has no layers of (sent from another app, or before the app was
     * restarted): the G-code kept on the phone is read, else the file is fetched from the printer.
     */
    private fun checkPrint() {
        val st = _monitor.value
        val s = st.status ?: return
        if (st.loading || s.state.uppercase() !in setOf("PREPARE", "RUNNING", "PAUSE", "FINISH", "FAILED")) return
        if (st.toolpaths != null && st.shownLayer() != null) return
        val key = MonitorUi.jobKey(s.fileName).ifEmpty { MonitorUi.jobKey(s.gcodeFile) }
        val tried = "$key|${s.gcodeFile}"
        if (key.isEmpty() || tried == monitorTried) return
        monitorTried = tried
        val printer = st.printer ?: return
        _monitor.update { it.copy(loading = true, note = "印刷中のファイルを探しています…") }
        fetchJob = viewModelScope.launch {
            val r = runCatching { withContext(Dispatchers.IO) { findPrint(printer, s, key) } }
            val got = r.getOrNull()
            _monitor.update {
                if (got != null) it.copy(loading = false, toolpaths = got.first, job = key, note = "", studioPrepare = got.second)
                else it.copy(loading = false, note = "印刷中のファイルを読み込めませんでした" +
                    (r.exceptionOrNull()?.message?.let { m -> "（$m）" } ?: "（プリンターに見つかりません）"))
            }
        }
    }

    /** The layers of the print [key]: from the G-code kept on the phone, or fetched from the printer; null if none. */
    private suspend fun findPrint(printer: BambuPrinter, s: PrinterStatus, key: String): Pair<Toolpaths, Int>? {
        val kept = File(monitorDir, "print.gcode")
        val meta = File(monitorDir, "job.json")
        if (kept.exists() && meta.exists() && runCatching { JSONObject(meta.readText()).optString("job") }.getOrNull() == key) {
            _monitor.update { it.copy(note = "スマホに残っているファイルを読み込んでいます…") }
            return parse(kept)?.let { it to (PrintEstimate.studioTimes(kept)?.second ?: -1) }
        }
        // on the printer's storage (the FTP root is /sdcard)
        val names = LinkedHashSet<String>()
        val file = s.gcodeFile.removePrefix("/mnt").removePrefix("/sdcard/").removePrefix("/")
        if (file.isNotEmpty() && !s.gcodeFile.startsWith("/data")) names += file
        val job = s.fileName.substringAfterLast('/')
        if (job.endsWith(".gcode") || job.endsWith(".3mf")) { names += job; names += "cache/$job" }
        for (ext in listOf(".gcode", ".gcode.3mf", ".3mf")) { names += "$key$ext"; names += "cache/$key$ext" }
        val plate = s.gcodeFile.substringAfterLast('/').takeIf { it.endsWith(".gcode") && it.startsWith("plate_") }
        val dir = monitorDir.apply { mkdirs() }
        val tmp = File(dir, "fetch.tmp")
        val ftp = BambuFtp(printer)
        try {
            for (n in names) {
                _monitor.update { it.copy(note = "プリンターからファイルを取得しています…（$n）") }
                val ok = tmp.outputStream().buffered().use { o ->
                    ftp.download(n, o) { got -> _monitor.update { it.copy(note = "プリンターからファイルを取得しています… ${got / 1024} KB") } }
                }
                if (!ok) continue
                _monitor.update { it.copy(note = "G-code を読み込んでいます…") }
                val gcode = File(dir, "print.gcode.tmp")
                if (!toGcode(tmp, gcode, plate)) continue
                val dst = File(dir, "print.gcode")
                dst.delete()
                if (!gcode.renameTo(dst)) { gcode.copyTo(dst, overwrite = true); gcode.delete() }
                meta.writeText(JSONObject().put("job", key).toString())
                return parse(dst)?.let { it to (PrintEstimate.studioTimes(dst)?.second ?: -1) }
            }
        } finally {
            tmp.delete()
        }
        return null
    }

    /** [src] as plain G-code into [dst]: copied, or (a .3mf) its plate's G-code taken out. */
    private fun toGcode(src: File, dst: File, plate: String?): Boolean {
        val zip = src.inputStream().use { val b = ByteArray(2); it.read(b) == 2 && b[0] == 'P'.code.toByte() && b[1] == 'K'.code.toByte() }
        if (!zip) { src.copyTo(dst, overwrite = true); return true }
        val wanted = Regex("Metadata/plate_\\d+\\.gcode")
        ZipInputStream(src.inputStream().buffered()).use { z ->
            while (true) {
                val e = z.nextEntry ?: break
                val hit = if (plate != null) e.name == "Metadata/$plate" else wanted.matches(e.name)
                if (hit) { dst.outputStream().use { z.copyTo(it) }; return true }
            }
        }
        return false
    }

    private suspend fun parse(file: File): Toolpaths? = withContext(Dispatchers.Default) {
        Toolpaths.parse(file).takeIf { it.layerCount > 0 }
    }

    /** The G-code sent, kept as the monitor's print [key]. */
    private fun keep(gcode: File, key: String) {
        val dir = monitorDir.apply { mkdirs() }
        gcode.copyTo(File(dir, "print.gcode"), overwrite = true)
        File(dir, "job.json").writeText(JSONObject().put("job", key).toString())
    }

    private fun describe(e: Exception): String = when (e) {
        is java.net.SocketTimeoutException, is java.net.ConnectException, is java.net.NoRouteToHostException ->
            "プリンターに接続できません。IP アドレス、同じ Wi-Fi にいるか、LAN モードと開発者モードが有効かを確認してください。"
        else -> e.message ?: e.toString()
    }

    override fun onCleared() {
        mqtt?.close()
        super.onCleared()
    }
}
