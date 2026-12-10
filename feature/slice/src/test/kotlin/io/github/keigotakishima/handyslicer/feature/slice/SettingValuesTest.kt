package io.github.keigotakishima.handyslicer.feature.slice

import io.github.keigotakishima.handyslicer.engine.OptionDef
import io.github.keigotakishima.handyslicer.engine.OptionType
import io.github.keigotakishima.handyslicer.engine.SettingsSchema
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SettingValuesTest {
    private fun def(type: OptionType, min: Double? = null, max: Double? = null, vector: Boolean = false) = OptionDef(
        key = "k", type = type, vector = vector, nullable = false, label = "k", tooltip = "", unit = "",
        min = min, max = max, mode = 0, multiline = false, choices = emptyList(), openChoices = false, default = "",
    )

    @Test
    fun listValuesRepeatForEveryExtruder() {
        assertEquals("220,220", SettingsSchema.listValue("220", 2, OptionType.INT))
        assertEquals("15%", SettingsSchema.listValue("15%", 1, OptionType.PERCENT))
        assertEquals("\"G28\\nM104\";\"G28\\nM104\"", SettingsSchema.listValue("G28\nM104", 2, OptionType.STRING))
    }

    @Test
    fun firstEntryOfSerializedLists() {
        assertEquals("0.4", SettingsSchema.firstEntry("0.4,0.6", true, OptionType.FLOAT))
        assertEquals("a;b", SettingsSchema.firstEntry("\"a;b\";\"c\"", true, OptionType.STRING))
        assertEquals("x\ny", SettingsSchema.firstEntry("\"x\\ny\"", true, OptionType.STRING))
        assertEquals("1,2", SettingsSchema.firstEntry("1,2", false, OptionType.STRING))
    }

    @Test
    fun numbersAreCheckedAgainstTheRange() {
        assertTrue(isValidNumber(def(OptionType.FLOAT, 0.0, 1.0), "0.5"))
        assertFalse(isValidNumber(def(OptionType.FLOAT, 0.0, 1.0), "1.5"))
        assertFalse(isValidNumber(def(OptionType.INT), "1.5"))
        assertTrue(isValidNumber(def(OptionType.PERCENT, 0.0, 100.0), "15%"))
        assertTrue(isValidNumber(def(OptionType.FLOAT_OR_PERCENT, 0.0, 10.0), "50%"))
        assertFalse(isValidNumber(def(OptionType.FLOAT), "abc"))
    }

    @Test
    fun goingBackToTheProfileValueDropsTheChange() {
        var overrides = mapOf<String, String>()
        val d = def(OptionType.INT)
        fun values() = SettingValues({ "3" }, overrides) { k, v -> overrides = if (v == null) overrides - k else overrides + (k to v) }
        values().set(d, "4")
        assertEquals(mapOf("k" to "4"), overrides)
        values().set(d, "3")
        assertTrue(overrides.isEmpty())
    }

    @Test
    fun plusMinusSteps() {
        assertEquals("4", stepValue(def(OptionType.INT), "3", 1))
        assertEquals("0.22", stepValue(def(OptionType.FLOAT, 0.0, 1.0), "0.2", 2))
        assertEquals("1.00", stepValue(def(OptionType.FLOAT, 0.0, 1.0), "0.995", 1)) // clamped to max
        assertEquals("16%", stepValue(def(OptionType.PERCENT, 0.0, 100.0), "15%", 1))
        assertEquals("205", stepValue(def(OptionType.FLOAT), "200", 1))
        assertEquals("49%", stepValue(def(OptionType.FLOAT_OR_PERCENT), "50%", -1))
        assertEquals(null, stepValue(def(OptionType.FLOAT), "abc", 1))
    }
}
