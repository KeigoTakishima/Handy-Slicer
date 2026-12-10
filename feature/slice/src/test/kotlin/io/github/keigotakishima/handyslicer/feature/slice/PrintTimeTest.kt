package io.github.keigotakishima.handyslicer.feature.slice

import io.github.keigotakishima.handyslicer.printer.PrinterStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File

class PrintTimeTest {

    @Test
    fun readsBambuStudioTimesFromTheHeader() {
        assertEquals(3723, PrintEstimate.seconds("1h 2m 3s"))
        assertEquals(90061, PrintEstimate.seconds("1d 1h 1m 1s"))
        assertNull(PrintEstimate.seconds("N/A"))
        val f = File.createTempFile("est", ".gcode").apply {
            writeText("; HEADER_BLOCK_START\n; model printing time: 50m 0s; total estimated time: 58m 20s\n; HEADER_BLOCK_END\nG28\n")
        }
        assertEquals(3500 to 500, PrintEstimate.studioTimes(f))
        f.delete()
    }

    @Test
    fun timeLeftIncludesTheCalibrationStillToCome() {
        val preparing = PrinterStatus(state = "PREPARE", remainingMinutes = 60, layer = 0)
        val start = 1_000_000L
        val ui = MonitorUi(status = preparing, studioPrepare = 500, extra = 300, prepStart = start)
        // at the start: all of it
        assertEquals(3600 + 300, ui.remainingSeconds(start))
        // half way through the preparation (800 s in all): half of it
        assertEquals(3600 + 150, ui.remainingSeconds(start + 400_000))
        // printing: the printer's count only
        val printing = ui.copy(status = PrinterStatus(state = "RUNNING", remainingMinutes = 40, layer = 3))
        assertEquals(2400, printing.remainingSeconds(start + 900_000))
    }

    @Test
    fun minutesAreRoundedUp() {
        assertEquals("1 分", PrintEstimate.text(1))
        assertEquals("1 時間 5 分", PrintEstimate.text(3900))
    }
}
