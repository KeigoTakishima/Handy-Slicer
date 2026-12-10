package dev.pocketcad.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/** 1.39: a cut reaches a little out of its face (no skin left), and the 終端 of a 押し出し (面まで / 全貫通). */
class ExtrudeEndTest {
    private fun line(p: Project, i: Int): Map<String, String> =
        p.toSpec().lines()[i].split('|').drop(1).associate { it.substringBefore('=') to it.substringAfter('=') }

    private val base = Feature.create("box", mapOf("h" to 10.0), mapOf(FACE_KEY to GROUND))
    private fun on(type: String, num: Map<String, Double>, strs: Map<String, String>) =
        Feature.create(type, num, mapOf(FACE_KEY to base.id) + strs)

    @Test fun aCutIntoAFaceReachesOutOfIt() {
        val cut = on("box", mapOf("h" to 4.0), mapOf("op" to "sub"))
        val l = line(Project(name = "t", features = listOf(base, cut)), 1)
        assertEquals("6", l["z"])        // the bottom stays: as deep as it was
        assertEquals("4.01", l["h"])     // the top 0.01 mm above the face
    }

    @Test fun aCutUpFromTheGroundReachesBelowIt() {
        val cut = Feature.create("box", mapOf("h" to 4.0), mapOf(FACE_KEY to GROUND, "op" to "sub", DIR_KEY to "up"))
        val l = line(Project(name = "t", features = listOf(base, cut)), 1)
        assertEquals("-0.01", l["z"]); assertEquals("4.01", l["h"])
    }

    @Test fun addedShapesAndSymmetricCutsAreAsTheyWere() {
        val add = on("box", mapOf("h" to 4.0), emptyMap())
        assertEquals("4", line(Project(name = "t", features = listOf(base, add)), 1)["h"])
        val sym = on("box", mapOf("h" to 4.0), mapOf("op" to "sub", DIR_KEY to "sym"))
        assertEquals("4", line(Project(name = "t", features = listOf(base, sym)), 1)["h"])
    }

    @Test fun theEndGoesToTheCore() {
        val all = on("sketch", mapOf("h" to 3.0), mapOf("op" to "sub", "end" to "all", PTS_KEY to "-5,-5;5,-5;5,5;-5,5"))
        val l = line(Project(name = "t", features = listOf(base, all)), 1)
        assertEquals("all", l["end"]); assertEquals("down", l["edir"])
        assertNull(l["upto"])
        val face = all.copy(str = all.str + mapOf("end" to "face", UPTO_KEY to "0,0,4,0,0,1"))
        val m = line(Project(name = "t", features = listOf(base, face)), 1)
        assertEquals("face", m["end"]); assertEquals("0,0,4,0,0,1", m["upto"])
        // the choice shows for a 押し出し on a face only
        assertFalse(Feature.create("sketch").choiceShown("end"))
    }
}
