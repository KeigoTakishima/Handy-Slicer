package dev.pocketcad.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** パターン (1.17): copies of earlier features in a row / grid or around an axis, and what the core gets for it. */
class PatternTest {
    private fun line(spec: String, i: Int): Map<String, String> =
        spec.lines()[i].split('|').drop(1).associate { it.substringBefore('=') to it.substringAfter('=') }

    @Test fun linearPatternTellsTheCoreItsSourcesAndDirections() {
        val box = Feature.create("box", mapOf("w" to 10.0, "d" to 10.0, "h" to 5.0))
        val cyl = Feature.create("cylinder", mapOf("dia" to 4.0, "h" to 5.0, "z" to 5.0))
        val pat = Feature.create("pattern", mapOf("n1" to 3.0, "d1" to 12.0), mapOf(SRC_KEY to cyl.id, "dir1" to "y", "dir2" to "z"))
        val p = Project(name = "t", features = listOf(box, cyl, pat))
        val l = line(p.toSpec(), 2)
        assertTrue(p.toSpec().lines()[2].startsWith("pattern|"))
        assertEquals("@1", l["src"])
        assertEquals("lin", l["kind"])
        assertEquals("3", l["n1"]); assertEquals("12", l["d1"])
        assertEquals("0", l["ux"]); assertEquals("1", l["uy"]); assertEquals("1", l["vz"])
        assertEquals(listOf(0, 1), p.patternCandidates(2))
        assertTrue(pat.summary().startsWith("直線 3 × 1"))
    }

    @Test fun circularPatternTurnsAboutAnAxisOrARoundFeature() {
        val box = Feature.create("box", mapOf("w" to 60.0, "d" to 60.0, "h" to 5.0))
        val hub = Feature.create("cylinder", mapOf("dia" to 10.0, "h" to 5.0, "x" to 10.0, "y" to -4.0, "z" to 5.0))
        val hole = Feature.create("cylinder", mapOf("dia" to 3.0, "h" to 5.0, "x" to 25.0, "z" to 0.0), mapOf("op" to "sub"))
        var pat = Feature.create("pattern", mapOf("n" to 4.0, "ca" to 2.0, "cb" to 3.0), mapOf(SRC_KEY to hole.id, "kind" to "circ"))
        var p = Project(name = "t", features = listOf(box, hub, hole, pat))
        var l = line(p.toSpec(), 3)
        assertEquals("@2", l["src"])
        assertEquals("2", l["cx"]); assertEquals("3", l["cy"]); assertEquals("0", l["cz"]); assertEquals("1", l["az"])
        // about the X axis: the values are Y and Z
        pat = pat.copy(str = pat.str + ("axis" to "x"))
        p = p.copy(features = p.features.dropLast(1) + pat)
        l = line(p.toSpec(), 3)
        assertEquals("0", l["cx"]); assertEquals("2", l["cy"]); assertEquals("3", l["cz"]); assertEquals("1", l["ax"])
        assertEquals("中心 Y", pat.label("ca"))
        // about the centre of the round hub (its axis is Z): the values are not used
        pat = pat.copy(str = pat.str + (CREF_KEY to hub.id))
        p = p.copy(features = p.features.dropLast(1) + pat)
        l = line(p.toSpec(), 3)
        assertEquals("10", l["cx"]); assertEquals("-4", l["cy"]); assertEquals("1", l["az"])
        assertFalse(pat.paramShown("ca"))
        assertFalse(pat.choiceShown("axis"))
        assertTrue(pat.paramShown("n"))
        assertFalse(pat.paramShown("n1"))
        assertEquals(listOf(1, 2), p.patternCentres(3))
    }

    @Test fun deletedOrLaterSourcesAreLeftOut() {
        val box = Feature.create("box")
        val pat = Feature.create("pattern", strs = mapOf(SRC_KEY to "${box.id},gone"))
        val p = Project(name = "t", features = listOf(box, pat))
        assertEquals("@0", line(p.toSpec(), 1)["src"])
        assertEquals(listOf(box.id, "gone"), pat.patternSources())
    }
}
