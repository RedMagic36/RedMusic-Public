package com.music.bitchord

import com.music.bitchord.data.autoeq.AutoEq
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The AutoEQ index, search and curve reading, against lines in the index's real shape. */
class AutoEqTest {

    // As results/INDEX.md writes them (captured 2026-11-28).
    private val index = """
        # Index
        This is a list of all equalization profiles. Target is in parentheses if there are results with multiple targets
        from the same source.

        - [1MORE Aero (ANC Off)](./HypetheSonics/GRAS%20RA0045%20in-ear/1MORE%20Aero%20(ANC%20Off)) by HypetheSonics on GRAS RA0045
        - [Sennheiser HD 600](./oratory1990/over-ear/Sennheiser%20HD%20600) by oratory1990
        - [Sennheiser HD 600](./crinacle/GRAS%2043AG-7%20over-ear/Sennheiser%20HD%20600) by crinacle on GRAS 43AG-7
        - [Sennheiser HD 6XX](./oratory1990/over-ear/Sennheiser%20HD%206XX) by oratory1990
        - [Sennheiser HD 600 (2020)](./Rtings/over-ear/Sennheiser%20HD%20600%20(2020)) by Rtings
        - [Apple AirPods Pro](./oratory1990/in-ear/Apple%20AirPods%20Pro) by oratory1990
    """.trimIndent()

    private val models = AutoEq.parseIndex(index)

    @Test
    fun `the index reads into models, with the rig when one is named`() {
        assertEquals(6, models.size)
        val aero = models[0]
        assertEquals("1MORE Aero (ANC Off)", aero.name)
        assertEquals("HypetheSonics", aero.source)
        assertEquals("GRAS RA0045", aero.rig)
        assertEquals("HypetheSonics · GRAS RA0045 · in-ear", aero.subtitle)
        val hd600 = models[1]
        assertNull(hd600.rig)
        assertEquals("oratory1990 · over-ear", hd600.subtitle)
        assertEquals("Sennheiser HD 600 · oratory1990", hd600.label)
    }

    @Test
    fun `a curve is fetched from the model's own folder`() {
        assertEquals(
            AutoEq.RESULTS + "HypetheSonics/GRAS%20RA0045%20in-ear/1MORE%20Aero%20(ANC%20Off)/" +
                "1MORE%20Aero%20(ANC%20Off)%20GraphicEQ.txt",
            AutoEq.profileUrl(models[0]),
        )
    }

    @Test
    fun `search puts the exact name first and keeps the index's source order`() {
        val found = AutoEq.search(models, "hd 600")
        assertEquals(
            listOf("Sennheiser HD 600", "Sennheiser HD 600", "Sennheiser HD 600 (2020)"),
            found.map { it.name },
        )
        assertEquals(listOf("oratory1990", "crinacle"), found.take(2).map { it.source })
    }

    @Test
    fun `search matches without spaces, by source, and needs every word`() {
        assertEquals(3, AutoEq.search(models, "hd600").size)
        assertEquals(listOf("crinacle"), AutoEq.search(models, "hd 600 crinacle").map { it.source })
        assertTrue(AutoEq.search(models, "hd 600 airpods").isEmpty())
        assertTrue(AutoEq.search(models, "   ").isEmpty())
    }

    @Test
    fun `a GraphicEQ text becomes seven fitted bands`() {
        val text = "GraphicEQ: " + (0 until 40).joinToString("; ") { i ->
            val hz = 20.0 * Math.pow(1_000.0, i / 39.0)
            // A plain bass lift: +6 dB under 100 Hz, flat above.
            "${"%.0f".format(java.util.Locale.ROOT, hz)} ${if (hz < 100) 6.0 else 0.0}"
        }
        val bands = AutoEq.bandsFromGraphicEq(text)
        assertNotNull(bands)
        assertEquals(7, bands!!.size)
        assertTrue("bass band lifted: $bands", bands[0] > 2f)
        assertTrue("mids left alone: $bands", bands.subList(2, 6).all { kotlin.math.abs(it) < 1.5f })
    }

    @Test
    fun `text without a GraphicEQ curve gives nothing`() {
        assertNull(AutoEq.bandsFromGraphicEq("Preamp: -6.3 dB\nFilter 1: ON LSC Fc 105 Hz Gain 6.5 dB Q 0.70"))
        assertNull(AutoEq.bandsFromGraphicEq("GraphicEQ: 20 1.0; 30 2.0"))
    }
}
