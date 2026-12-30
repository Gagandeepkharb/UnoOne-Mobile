package com.unoone.agent.core.platform

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OemProfileTest {
    @Test fun `manufacturers map to the right background-policy family`() {
        val cases = mapOf(
            "Xiaomi" to OemProfile.Family.XIAOMI, "Redmi" to OemProfile.Family.XIAOMI, "POCO" to OemProfile.Family.XIAOMI,
            "samsung" to OemProfile.Family.SAMSUNG,
            "HUAWEI" to OemProfile.Family.HUAWEI, "HONOR" to OemProfile.Family.HUAWEI,
            "OPPO" to OemProfile.Family.OPLUS, "realme" to OemProfile.Family.OPLUS,
            "OnePlus" to OemProfile.Family.OPLUS, "oplus" to OemProfile.Family.OPLUS,
            "vivo" to OemProfile.Family.VIVO, "iQOO" to OemProfile.Family.VIVO,
            "TECNO" to OemProfile.Family.TRANSSION, "Infinix" to OemProfile.Family.TRANSSION, "itel" to OemProfile.Family.TRANSSION,
            "ASUS" to OemProfile.Family.ASUS, "Meizu" to OemProfile.Family.MEIZU,
            "Google" to OemProfile.Family.GOOGLE_STOCK, "motorola" to OemProfile.Family.GOOGLE_STOCK,
            "Nokia" to OemProfile.Family.GOOGLE_STOCK, "Nothing" to OemProfile.Family.GOOGLE_STOCK,
        )
        cases.forEach { (m, f) -> assertEquals(m, f, OemProfile.of(m)) }
        assertEquals(OemProfile.Family.GENERIC, OemProfile.of("SomeNewBrand"))
        assertEquals(OemProfile.Family.GENERIC, OemProfile.of(null))
    }

    @Test fun `every family has owner wording, none leaks vendor jargon into a stock phone`() {
        OemProfile.Family.entries.forEach { f ->
            val text = OemProfile.guidance(f)
            assertTrue("guidance for $f", text.isNotBlank())
            assertTrue("mentions UnoOne: $f", text.contains("UnoOne"))
        }
        assertFalse(OemProfile.guidance(OemProfile.Family.GOOGLE_STOCK).contains("MIUI"))
        assertFalse(OemProfile.guidance(OemProfile.Family.GENERIC).contains("HyperOS"))
    }

    @Test fun `settings screens exist only for families that have them`() {
        assertEquals(1, OemProfile.autostartComponents(OemProfile.Family.XIAOMI).size)
        assertTrue(OemProfile.autostartComponents(OemProfile.Family.OPLUS).size >= 2)
        assertTrue(OemProfile.autostartComponents(OemProfile.Family.TRANSSION).isNotEmpty())
        assertTrue(OemProfile.autostartComponents(OemProfile.Family.SAMSUNG).isEmpty())
        assertTrue(OemProfile.autostartComponents(OemProfile.Family.GENERIC).isEmpty())
    }
}
