package io.github.keigotakishima.handyslicer.printer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.zip.ZipFile

class Gcode3mfTest {

    @Test
    fun packagesThePlateGcodeWithItsMd5() {
        val dir = File(System.getProperty("java.io.tmpdir"), "g3mf-${System.nanoTime()}").apply { mkdirs() }
        val gcode = File(dir, "a.gcode").apply {
            writeText("G1 X1 Y1\n; CONFIG_BLOCK_START\n; filament_type = PETG;PLA\n; filament_colour = #FF8000\n; nozzle_diameter = 0.4\n; CONFIG_BLOCK_END\n")
        }
        val out = File(dir, "a.gcode.3mf")
        val md5 = Gcode3mf.write(gcode, out, "job", "N1", 10, 3.2, 1.1)
        assertEquals(32, md5.length)
        ZipFile(out).use { z ->
            assertEquals(gcode.readText(), z.getInputStream(z.getEntry("Metadata/plate_1.gcode")).bufferedReader().readText())
            assertEquals(md5, z.getInputStream(z.getEntry("Metadata/plate_1.gcode.md5")).bufferedReader().readText())
            val info = z.getInputStream(z.getEntry("Metadata/slice_info.config")).bufferedReader().readText()
            assertTrue(info.contains("value=\"N1\""))
            assertTrue(info.contains("type=\"PETG\"") && info.contains("#FF8000"))
            assertTrue(info.contains("layer_ranges=\"0 9\""))
        }
        dir.deleteRecursively()
    }
}
