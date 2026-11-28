package `in`.moonman.hishaab.sync.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource

/** SPEC §4.2 / R-M020-2. Cases copied from the backend's SenderIdsTest, plus the spec's own. */
class SenderIdsTest {

    @ParameterizedTest
    @CsvSource(
        // AC-M020-3
        "AX-AXISBK-S, AXISBK",
        "JD-SBIINB, SBIINB",
        "VM-SBIUPI-T, SBIUPI",
        // backend SenderIdsTest
        "VM-SBIINB, SBIINB",
        "JD-SBICRD-T, SBICRD",
        "ax-axisbk-s, AXISBK",
        "AXISBK, AXISBK",
        "BZ-VMPROMOS-P, VMPROMOS",
    )
    fun AC_M020_3_middlePartOfHeaderIds(sender: String, expected: String) {
        assertEquals(expected, SenderIds.middlePart(sender))
    }

    @ParameterizedTest
    // AC-M020-3: +919876543210, 56767; R-M020-2: 09876543210; the rest from the backend test.
    @ValueSource(strings = ["+919876543210", "56767", "09876543210", "9876543210", "AX-AXIS1K-S", "AX-AB-S", "", "AX--S", "X-AXISBK-S-EXTRA", "bank@example.com"])
    fun AC_M020_3_nonHeadersReturnNull(sender: String) {
        assertNull(SenderIds.middlePart(sender))
    }
}
