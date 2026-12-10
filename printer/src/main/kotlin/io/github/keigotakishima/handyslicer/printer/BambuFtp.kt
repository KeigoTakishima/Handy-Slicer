package io.github.keigotakishima.handyslicer.printer

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.File
import java.io.IOException
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import javax.net.ssl.SSLSocket


/**
 * Uploads files to the printer's storage (SD card / internal storage) over implicit FTPS on port 990,
 * user "bblp", password = LAN access code.
 */
class BambuFtp(private val printer: BambuPrinter) {

    /** Uploads [file] as [remoteName] in the storage root; [onProgress] gets 0..100. */
    suspend fun upload(file: File, remoteName: String, onProgress: (Int) -> Unit = {}) = withContext(Dispatchers.IO) {
        val control = connectTls(printer.ip, PORT)
        control.use { sock ->
            val reader = BufferedReader(InputStreamReader(sock.inputStream, Charsets.UTF_8))
            val writer = sock.outputStream
            expect(reader, 220)
            command(writer, reader, "USER bblp", 331, 230)
            command(writer, reader, "PASS ${printer.accessCode}", 230)
            command(writer, reader, "PBSZ 0", 200)
            command(writer, reader, "PROT P", 200)
            command(writer, reader, "TYPE I", 200)
            val pasv = command(writer, reader, "PASV", 227)
            val dataPort = parsePasvPort(pasv)
            send(writer, "STOR $remoteName")
            // Data channel: plain TCP, then TLS on top. Passing the control channel's host and port
            // lets the TLS layer resume the control session, which the printer's FTP server requires.
            val plain = Socket().apply { connect(InetSocketAddress(printer.ip, dataPort), TIMEOUT_MS) }
            val data = BambuTls.socketFactory.createSocket(plain, printer.ip, PORT, true) as SSLSocket
            expect(reader, 150, 125)
            data.use {
                data.startHandshake()
                val out = data.outputStream
                val total = file.length().coerceAtLeast(1)
                var sent = 0L
                var lastPercent = -1
                file.inputStream().use { input ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        sent += n
                        val pct = (sent * 100 / total).toInt()
                        if (pct != lastPercent) { lastPercent = pct; onProgress(pct) }
                    }
                }
                out.flush()
            }
            expect(reader, 226, 250)
            runCatching { send(writer, "QUIT") }
        }
    }

    /**
     * Downloads [remotePath] into [out]; false if the printer has no such file. [onProgress] gets the bytes so far.
     */
    suspend fun download(remotePath: String, out: OutputStream, onProgress: (Long) -> Unit = {}): Boolean = withContext(Dispatchers.IO) {
        val control = connectTls(printer.ip, PORT)
        control.use { sock ->
            val reader = BufferedReader(InputStreamReader(sock.inputStream, Charsets.UTF_8))
            val writer = sock.outputStream
            expect(reader, 220)
            command(writer, reader, "USER bblp", 331, 230)
            command(writer, reader, "PASS ${printer.accessCode}", 230)
            command(writer, reader, "PBSZ 0", 200)
            command(writer, reader, "PROT P", 200)
            command(writer, reader, "TYPE I", 200)
            val pasv = command(writer, reader, "PASV", 227)
            val dataPort = parsePasvPort(pasv)
            send(writer, "RETR $remotePath")
            val plain = Socket().apply { connect(InetSocketAddress(printer.ip, dataPort), TIMEOUT_MS) }
            val first = readReply(reader)
            if (first.first !in setOf(150, 125)) {
                runCatching { plain.close() }
                runCatching { send(writer, "QUIT") }
                if (first.first == 550 || first.first == 450) return@use false
                throw IOException("FTP エラー（RETR → ${first.second}）")
            }
            val data = BambuTls.socketFactory.createSocket(plain, printer.ip, PORT, true) as SSLSocket
            data.use {
                data.soTimeout = 30_000
                data.startHandshake()
                val input = data.inputStream
                val buf = ByteArray(64 * 1024)
                var got = 0L
                var lastReport = 0L
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    got += n
                    if (got - lastReport >= 256 * 1024) { lastReport = got; onProgress(got) }
                }
                onProgress(got)
            }
            out.flush()
            expect(reader, 226, 250)
            runCatching { send(writer, "QUIT") }
            true
        }
    }

    /** One (possibly multi-line) reply: its code and last line. */
    private fun readReply(reader: BufferedReader): Pair<Int, String> {
        var line = reader.readLine() ?: throw IOException("プリンターとの接続が切れました")
        val code = line.take(3)
        if (line.length > 3 && line[3] == '-') {
            while (true) {
                val next = reader.readLine() ?: break
                if (next.startsWith("$code ")) { line = next; break }
            }
        }
        return (code.toIntOrNull() ?: throw IOException("FTP の応答が不正です: $line")) to line
    }

    private fun connectTls(host: String, port: Int): SSLSocket {
        val plain = Socket().apply {
            connect(InetSocketAddress(host, port), TIMEOUT_MS)
            soTimeout = 30_000
        }
        return (BambuTls.socketFactory.createSocket(plain, host, port, true) as SSLSocket).apply { startHandshake() }
    }

    private fun send(writer: OutputStream, line: String) {
        writer.write("$line\r\n".toByteArray(Charsets.UTF_8))
        writer.flush()
    }

    private fun command(writer: OutputStream, reader: BufferedReader, line: String, vararg ok: Int): String {
        send(writer, line)
        return expect(reader, *ok, sent = line.substringBefore(' ').let { if (it == "PASS") "PASS ****" else line })
    }

    /** Reads one (possibly multi-line) reply and checks its code. */
    private fun expect(reader: BufferedReader, vararg ok: Int, sent: String = ""): String {
        var line = reader.readLine() ?: throw IOException("プリンターとの接続が切れました")
        val code = line.take(3)
        if (line.length > 3 && line[3] == '-') {
            while (true) {
                val next = reader.readLine() ?: break
                if (next.startsWith("$code ")) { line = next; break }
            }
        }
        val n = code.toIntOrNull() ?: throw IOException("FTP の応答が不正です: $line")
        if (n !in ok) {
            if (n == 530) throw IOException("アクセスコードが違います（FTP: $line）")
            throw IOException("FTP エラー（$sent → $line）")
        }
        return line
    }

    companion object {
        private const val PORT = 990
        private const val TIMEOUT_MS = 8000

        /** "227 Entering Passive Mode (192,168,1,5,195,80)." → 50000 */
        fun parsePasvPort(reply: String): Int {
            val nums = reply.substringAfter('(').substringBefore(')').split(',').map { it.trim().toInt() }
            require(nums.size == 6) { "PASV の応答が不正です: $reply" }
            return nums[4] * 256 + nums[5]
        }
    }
}
