package `in`.moonman.hishaab.sync.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory

/** SPEC §4.1 / R-M020-1. Vectors come straight from the backend's contract folder (never duplicated). */
class SmsIdTest {

    private fun vectors() = Json.parseToJsonElement(
        checkNotNull(javaClass.getResource("/contract/sms-id-vectors.json")) { "sms-id-vectors.json not on the test classpath" }.readText(),
    ).jsonObject.getValue("vectors").jsonArray.map { it.jsonObject }

    @TestFactory
    fun AC_M020_1_everySharedVectorGivesTheExpectedId(): List<DynamicTest> {
        val vs = vectors()
        check(vs.isNotEmpty())
        return vs.map { v ->
            DynamicTest.dynamicTest(v.getValue("name").jsonPrimitive.content) {
                val id = SmsId.of(
                    sender = v.getValue("sender").jsonPrimitive.content,
                    body = v.getValue("body").jsonPrimitive.content,
                    receivedAtMs = v.getValue("receivedAtMs").jsonPrimitive.long,
                )
                assertEquals(v.getValue("expectedId").jsonPrimitive.content, id)
            }
        }
    }

    @Test
    fun AC_M020_2_trailingSpaceAndCrlfAreNotNormalised() {
        val raw = "Rs.2,000 spent on card ending 0000 at SHOP on 15/11/26. \r\nAvl Lmt Rs.48,000 "
        val trimmed = "Rs.2,000 spent on card ending 0000 at SHOP on 15/11/26.\nAvl Lmt Rs.48,000"
        assertNotEquals(SmsId.of("JD-ABCCRD-T", raw, 1L), SmsId.of("JD-ABCCRD-T", trimmed, 1L))
        assertNotEquals(SmsId.of("JD-ABCCRD-T", raw, 1L), SmsId.of("jd-abccrd-t", raw, 1L))
        assertNotEquals(SmsId.of("JD-ABCCRD-T", raw, 1L), SmsId.of("JD-ABCCRD-T ", raw, 1L))
    }

    @Test
    fun idIsLowercaseHexSha256() {
        val id = SmsId.of("AX-AXISBK-S", "x", 0L)
        assertEquals(64, id.length)
        assertEquals(id.lowercase(), id)
        // sha256("AX-AXISBK-S\nx\n0"), computed independently.
        assertEquals(java.security.MessageDigest.getInstance("SHA-256").digest("AX-AXISBK-S\nx\n0".toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }, id)
    }
}
