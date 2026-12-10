package io.github.keigotakishima.handyslicer.printer

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import javax.net.ssl.SSLSocket

/** What the printer last reported about the current print. */
data class PrinterStatus(
    /** IDLE, PREPARE, RUNNING, PAUSE, FINISH, FAILED, ... */
    val state: String = "",
    val percent: Int = 0,
    val remainingMinutes: Int = 0,
    val layer: Int = 0,
    val totalLayers: Int = 0,
    val fileName: String = "",
    val printError: Int = 0,
    val nozzleTemp: Double = 0.0,
    val bedTemp: Double = 0.0,
    val nozzleTarget: Double = 0.0,
    val bedTarget: Double = 0.0,
    /** The file being printed as the printer names it (e.g. /sdcard/x.gcode, or the plate's G-code in a .gcode.3mf). */
    val gcodeFile: String = "",
    /** When the print started, by the printer's clock (epoch seconds; 0 unknown). */
    val gcodeStartTime: Long = 0,
) {
    /** Something is being printed (or about to be). */
    val busy: Boolean get() = state.uppercase() in setOf("PREPARE", "RUNNING", "PAUSE", "SLICING")

    val stateLabel: String get() = when (state.uppercase()) {
        "IDLE" -> "待機中"; "PREPARE" -> "準備中"; "RUNNING" -> "印刷中"; "PAUSE" -> "一時停止中"
        "FINISH" -> "完了"; "FAILED" -> "失敗・中止"; "SLICING" -> "準備中"; "" -> "不明"; else -> state
    }
}

/**
 * Minimal MQTT 3.1.1 client for the printer's local broker (TLS, port 8883, user "bblp",
 * password = access code). Publishes commands to device/<serial>/request and follows
 * device/<serial>/report.
 */
class BambuMqtt(private val printer: BambuPrinter) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var socket: SSLSocket? = null
    private var out: OutputStream? = null
    private val writeLock = Any()
    private var sequence = 1
    private var readerJob: Job? = null

    private val _status = MutableStateFlow(PrinterStatus())
    val status: StateFlow<PrinterStatus> = _status

    /** Set when the connection drops (message for the user). */
    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error

    /** When the printer last reported (ms): a connection that stays open but brings nothing is a dozing printer. */
    @Volatile
    var lastReportAt = 0L
        private set

    /** Connects, subscribes to the report topic and asks for the full status. */
    suspend fun connect(timeoutMs: Int = 8000) = withContext(Dispatchers.IO) {
        val plain = Socket().apply { connect(InetSocketAddress(printer.ip, 8883), timeoutMs) }
        val s = BambuTls.socketFactory.createSocket(plain, printer.ip, 8883, true) as SSLSocket
        s.soTimeout = 15_000
        s.startHandshake()
        socket = s
        out = s.outputStream
        val input = DataInputStream(s.inputStream.buffered())

        write(connectPacket("handyslicer-${System.currentTimeMillis() % 100000}", "bblp", printer.accessCode))
        val (type, body) = readPacket(input)
        if (type != 2 || body.size < 2) throw IOException("MQTT の応答が不正です")
        when (body[1].toInt()) {
            0 -> Unit
            4, 5 -> throw IOException("アクセスコードが違います（MQTT）")
            else -> throw IOException("MQTT 接続が拒否されました（コード ${body[1]}）")
        }
        s.soTimeout = 0
        write(subscribePacket(1, "device/${printer.serial}/report"))

        readerJob = scope.launch {
            try {
                while (isActive) {
                    val (t, b) = readPacket(input)
                    if (t == 3) onPublish(b)
                }
            } catch (e: Exception) {
                if (isActive) _error.value = "プリンターとの接続が切れました（${e.message ?: e.javaClass.simpleName}）"
            }
        }
        scope.launch {
            while (isActive) {
                delay(20_000)
                runCatching { write(byteArrayOf(0xC0.toByte(), 0)) } // PINGREQ
            }
        }
        pushAll()
    }

    fun pushAll() = publish(JSONObject().put("pushing", JSONObject()
        .put("sequence_id", nextSeq()).put("command", "pushall").put("version", 1).put("push_target", 1)))

    /** Prints a G-code file already on the printer ([path] is absolute, e.g. /sdcard/x.gcode). */
    fun printGcodeFile(path: String) = publish(JSONObject().put("print", JSONObject()
        .put("sequence_id", nextSeq()).put("command", "gcode_file").put("param", path)))

    /**
     * Prints plate 1 of the .gcode.3mf [fileName] already in the storage root (what Bambu Studio sends;
     * the A1 / A1 mini start only this). [md5] is the plate G-code's.
     */
    fun printProject(fileName: String, job: String, md5: String) = publish(JSONObject().put("print", JSONObject()
        .put("sequence_id", nextSeq()).put("command", "project_file").put("param", Gcode3mf.GCODE_ENTRY)
        .put("project_id", "0").put("profile_id", "0").put("task_id", "0").put("subtask_id", "0").put("subtask_name", job)
        .put("url", "ftp:///$fileName").put("md5", md5).put("timelapse", false).put("bed_type", "auto")
        .put("bed_levelling", true).put("flow_cali", true).put("vibration_cali", true).put("layer_inspect", false)
        .put("use_ams", false).put("ams_mapping", org.json.JSONArray())))

    /** Runs G-code lines on the printer (as Bambu Studio's controls do; only while it is not printing). */
    fun gcodeLine(gcode: String) = publish(JSONObject().put("print", JSONObject()
        .put("sequence_id", nextSeq()).put("command", "gcode_line").put("param", gcode)))

    /** Homes all axes (Bambu Studio's home button: "G28" when not printing). */
    fun home() = gcodeLine("G28 \n")

    fun pause() = control("pause")
    fun resume() = control("resume")
    fun stop() = control("stop")

    private fun control(cmd: String) = publish(JSONObject().put("print", JSONObject()
        .put("sequence_id", nextSeq()).put("command", cmd).put("param", "")))

    private fun nextSeq() = (sequence++).toString()

    private fun publish(json: JSONObject) {
        scope.launch {
            runCatching { write(publishPacket("device/${printer.serial}/request", json.toString().toByteArray())) }
                .onFailure { _error.value = "コマンドを送れませんでした（${it.message}）" }
        }
    }

    private fun onPublish(body: ByteArray) {
        val topicLen = ((body[0].toInt() and 0xFF) shl 8) or (body[1].toInt() and 0xFF)
        val payload = String(body, 2 + topicLen, body.size - 2 - topicLen, Charsets.UTF_8)
        val print = runCatching { JSONObject(payload).optJSONObject("print") }.getOrNull() ?: return
        lastReportAt = System.currentTimeMillis()
        // the printer's answer to a command: a refusal is shown
        if (print.has("command") && print.optString("result").equals("fail", true)) {
            val why = print.optString("reason").ifEmpty { print.optString("err_code") }
            _error.value = "プリンターが「${print.optString("command")}」を受け付けませんでした" + if (why.isNotEmpty()) "（$why）" else ""
        }
        // P1/A1 send only the fields that changed: merge into the last status.
        val s = _status.value
        _status.value = s.copy(
            state = print.optString("gcode_state", s.state).ifEmpty { s.state },
            percent = print.optInt("mc_percent", s.percent),
            remainingMinutes = print.optInt("mc_remaining_time", s.remainingMinutes),
            layer = print.optInt("layer_num", s.layer),
            totalLayers = print.optInt("total_layer_num", s.totalLayers),
            fileName = print.optString("subtask_name", s.fileName).ifEmpty { s.fileName },
            printError = print.optInt("print_error", s.printError),
            nozzleTemp = print.optDouble("nozzle_temper", s.nozzleTemp),
            bedTemp = print.optDouble("bed_temper", s.bedTemp),
            nozzleTarget = print.optDouble("nozzle_target_temper", s.nozzleTarget),
            bedTarget = print.optDouble("bed_target_temper", s.bedTarget),
            gcodeFile = print.optString("gcode_file", s.gcodeFile).ifEmpty { s.gcodeFile },
            gcodeStartTime = print.optString("gcode_start_time", "").toLongOrNull() ?: s.gcodeStartTime,
        )
    }

    fun close() {
        scope.cancel()
        runCatching { write(byteArrayOf(0xE0.toByte(), 0)) } // DISCONNECT
        runCatching { socket?.close() }
    }

    private fun write(packet: ByteArray) = synchronized(writeLock) {
        val o = out ?: throw IOException("not connected")
        o.write(packet)
        o.flush()
    }

    companion object {
        internal fun connectPacket(clientId: String, user: String, password: String): ByteArray {
            val vh = ByteArrayOutputStream().apply {
                writeString("MQTT")
                write(4)                // protocol level 3.1.1
                write(0xC2)             // user name, password, clean session
                write(0); write(60)     // keep alive 60 s
                writeString(clientId); writeString(user); writeString(password)
            }.toByteArray()
            return fixedHeader(0x10, vh)
        }

        internal fun subscribePacket(id: Int, topic: String): ByteArray {
            val body = ByteArrayOutputStream().apply {
                write(id shr 8); write(id and 0xFF)
                writeString(topic)
                write(0) // QoS 0
            }.toByteArray()
            return fixedHeader(0x82, body)
        }

        internal fun publishPacket(topic: String, payload: ByteArray): ByteArray {
            val body = ByteArrayOutputStream().apply { writeString(topic); write(payload) }.toByteArray()
            return fixedHeader(0x30, body)
        }

        private fun fixedHeader(type: Int, body: ByteArray): ByteArray {
            val o = ByteArrayOutputStream()
            o.write(type)
            var len = body.size
            do {
                var b = len % 128
                len /= 128
                if (len > 0) b = b or 0x80
                o.write(b)
            } while (len > 0)
            o.write(body)
            return o.toByteArray()
        }

        private fun ByteArrayOutputStream.writeString(s: String) {
            val b = s.toByteArray(Charsets.UTF_8)
            write(b.size shr 8); write(b.size and 0xFF); write(b)
        }

        /** Returns (packet type, body). */
        internal fun readPacket(input: DataInputStream): Pair<Int, ByteArray> {
            val first = input.read()
            if (first < 0) throw EOFException()
            var len = 0
            var mul = 1
            while (true) {
                val b = input.readUnsignedByte()
                len += (b and 0x7F) * mul
                if (b and 0x80 == 0) break
                mul *= 128
            }
            val body = ByteArray(len)
            input.readFully(body)
            return (first shr 4) to body
        }
    }
}
