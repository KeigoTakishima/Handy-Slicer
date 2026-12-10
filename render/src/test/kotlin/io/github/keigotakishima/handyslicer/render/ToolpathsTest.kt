package io.github.keigotakishima.handyslicer.render

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ToolpathsTest {
    private fun parse(gcode: String): Toolpaths {
        val f = File.createTempFile("toolpaths", ".gcode")
        f.writeText(gcode.trimIndent())
        return Toolpaths.parse(f).also { f.delete() }
    }

    @Test
    fun layersFeaturesAndArcs() {
        val tp = parse(
            """
            ; FEATURE: Custom
            G90
            M83
            G1 Z0.2 F600
            G1 X10 Y10
            G1 X20 Y10 E1 ; purge
            ; CHANGE_LAYER
            ; Z_HEIGHT: 0.2
            ; LAYER_HEIGHT: 0.2
            ; FEATURE: Outer wall
            G1 X30 Y10 E0.5
            G1 X30 Y20 E0.5
            G1 X40 Y20 ; travel
            ; CHANGE_LAYER
            ; LAYER_HEIGHT: 0.2
            G1 Z0.4
            ; FEATURE: Sparse infill
            G2 X50 Y20 I5 J0 E1
            G1 X50 Y30 E-0.8 ; retract, not drawn
            """,
        )
        assertEquals(3, tp.layerCount)
        assertEquals(0.4f, tp.layerZ[2], 1e-6f)
        assertTrue(ToolpathFeature.OUTER_WALL in tp.features)
        assertTrue(ToolpathFeature.SPARSE_INFILL in tp.features)
        // 1 purge + 2 wall segments and a travel (18 vertices each), then the half circle in 5 degree pieces,
        // a retraction marker (24) and the retracting move (a travel).
        assertEquals(18, tp.layerEnds[0])
        assertEquals(72, tp.layerEnds[1])
        assertTrue((tp.layerEnds[2] - 72 - 24 - 18) / 18 in 35..37) // give or take rounding
        assertTrue(ToolpathFeature.TRAVEL in tp.features)
        assertTrue(ToolpathFeature.RETRACTION in tp.features)
        assertEquals(tp.vertexCount * Toolpaths.BYTES_PER_VERTEX, tp.vertices.limit())
    }

    @Test
    fun oneMarkerPerRetractionIncludingWipe() {
        val tp = parse(
            """
            M83
            G1 X0 Y0 Z0.2
            G1 X10 Y0 E1
            G1 E-0.4 ; retract
            G1 X12 Y0 E-0.2 ; wipe, same retraction
            G1 X0 Y5 ; travel
            G1 E0.6 ; unretract
            G1 X10 Y5 E1
            G1 E-0.8
            G1 X10 Y10 E1
            """,
        )
        // 3 segments (18 each) + 2 retractions (24 each) + the wipe and the travel (18 each).
        assertEquals(3 * 18 + 2 * 24 + 2 * 18, tp.vertexCount)
    }

    @Test
    fun vertexStrideMatchesLayout() {
        // One segment along X at Z=0.2, width 0.4: every vertex must sit on the segment's footprint.
        val tp = parse(
            """
            M83
            ; LINE_WIDTH: 0.4
            ; FEATURE: Outer wall
            G1 X0 Y0 Z0.2
            G1 X10 Y0 E1
            """,
        )
        assertEquals(18, tp.vertexCount)
        val buf = tp.vertices
        for (v in 0 until tp.vertexCount) {
            val o = v * Toolpaths.BYTES_PER_VERTEX
            val x = buf.getFloat(o); val y = buf.getFloat(o + 4); val z = buf.getFloat(o + 8)
            assertTrue(x in -0.2001f..10.2001f, "vertex $v x=$x")
            assertTrue(y in -0.2001f..0.2001f, "vertex $v y=$y")
            assertTrue(z in -0.0001f..0.2001f, "vertex $v z=$z")
            assertEquals(ToolpathFeature.OUTER_WALL.ordinal, buf.get(o + 15).toInt(), "vertex $v feature")
        }
    }

    @Test
    fun movesKnowTheirLineAndLayer() {
        val f = File.createTempFile("toolpaths", ".gcode")
        f.writeText("M83\r\n; CHANGE_LAYER\n; LAYER_HEIGHT: 0.2\nG1 Z0.2\nG1 X10 Y0 E1\nG1 X10 Y5 E1 ; second\nG1 X20 Y5\n; CHANGE_LAYER\nG1 Z0.4\nG1 X0 Y5 E2\n")
        val tp = Toolpaths.parse(f)
        assertEquals(4, tp.moveEnds.size)
        assertEquals(0 until 3, tp.movesOf(0))
        assertEquals(3 until 4, tp.movesOf(1))
        assertEquals("G1 X10 Y0 E1", tp.lineOf(0))
        assertEquals("G1 X10 Y5 E1 ; second", tp.lineOf(1))
        assertEquals("G1 X20 Y5", tp.lineOf(2)) // the travel is a move too
        assertEquals("G1 X0 Y5 E2", tp.lineOf(3))
        assertEquals(tp.layerEnds[0], tp.moveEnds[2])
        assertEquals(5f, tp.movePositions[1 * 3 + 1])
        assertEquals(0.4f, tp.movePositions[3 * 3 + 2])
        f.delete()
    }

    @Test
    fun seamTuckIsDrawnApartFromOtherTravels() {
        val tp = parse(
            """
            M83
            ; CHANGE_LAYER
            ; LAYER_HEIGHT: 0.2
            ; FEATURE: Outer wall
            G1 X0 Y0 Z0.2
            G1 X10 Y0 E1
            ; HS_SEAM_TUCK
            G1 X12 Y0.5
            G1 X14 Y2
            ; HS_SEAM_TUCK_END
            G1 X30 Y30
            """,
        )
        assertTrue(ToolpathFeature.SEAM_TUCK in tp.features)
        assertTrue(ToolpathFeature.TRAVEL in tp.features)
        assertEquals(4 * 18, tp.vertexCount)
        val b = tp.vertices
        fun feature(v: Int) = b.get(v * Toolpaths.BYTES_PER_VERTEX + 15).toInt()
        assertEquals(ToolpathFeature.SEAM_TUCK.ordinal, feature(18))
        assertEquals(ToolpathFeature.SEAM_TUCK.ordinal, feature(36))
        assertEquals(ToolpathFeature.TRAVEL.ordinal, feature(54))
        // above the beads, so it shows
        assertTrue(b.getFloat(18 * Toolpaths.BYTES_PER_VERTEX + 8) > 0.2f)
    }

    @Test
    fun curvedWallsShareNormalsAtJoints() {
        val tp = parse(
            """
            M83
            ; CHANGE_LAYER
            ; LAYER_HEIGHT: 0.2
            ; FEATURE: Outer wall
            G1 X0 Y0 Z0.2
            G1 X10 Y0 E1
            G1 X20 Y3 E1
            """,
        )
        val b = tp.vertices
        fun n(v: Int) = (0..2).map { b.get(v * Toolpaths.BYTES_PER_VERTEX + 12 + it) }
        // end of the first segment's side = start of the second's, for both sides
        assertEquals(n(6 + 1), n(18 + 6 + 0))
        assertEquals(n(6 + 2), n(18 + 6 + 5))
        assertEquals(n(12 + 1), n(18 + 12 + 0))
    }
}
