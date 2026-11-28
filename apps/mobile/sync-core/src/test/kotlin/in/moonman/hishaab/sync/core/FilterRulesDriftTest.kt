package `in`.moonman.hishaab.sync.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * SPEC §4.3: the "backend" section of filter-rules.json must stay a verbatim copy of the backend's
 * classify/common.yml. Reads the backend file itself (put on the test classpath by Gradle), so a changed
 * backend rule fails this test until the phone rules are regenerated, re-versioned and re-approved.
 */
class FilterRulesDriftTest {

    /** Every single-quoted YAML scalar in common.yml ('' unescaped), plus every `name:` value. */
    private fun yamlScalars(): Set<String> {
        val text = checkNotNull(javaClass.getResource("/classify/common.yml")) { "backend common.yml not on the test classpath" }.readText()
        val quoted = Regex("""^\s*(?:-\s*)?(?:[a-z_]+:\s*)?'((?:[^']|'')*)'\s*$""")
        val name = Regex("""^\s*-\s*name:\s*(\S+)\s*$""")
        return text.lines().mapNotNull { line ->
            quoted.matchEntire(line)?.groupValues?.get(1)?.replace("''", "'") ?: name.matchEntire(line)?.groupValues?.get(1)
        }.toSet()
    }

    private fun jsonStrings(e: kotlinx.serialization.json.JsonElement, skipKeys: Set<String>): Set<String> = when (e) {
        is JsonPrimitive -> if (e.isString) setOf(e.content) else emptySet()
        is JsonArray -> e.flatMap { jsonStrings(it, skipKeys) }.toSet()
        is JsonObject -> e.filterKeys { it !in skipKeys }.values.flatMap { jsonStrings(it, skipKeys) }.toSet()
    }

    @Test
    fun backendSectionIsAVerbatimCopyOfCommonYml() {
        val json = Json.parseToJsonElement(checkNotNull(javaClass.getResource("/filter-rules.json")).readText()).jsonObject
        val phoneCopy = jsonStrings(json.getValue("backend"), skipKeys = setOf("checkOrder"))
        val backend = yamlScalars()
        assertEquals(backend - phoneCopy, emptySet<String>(), "in backend common.yml but not in filter-rules.json")
        assertEquals(phoneCopy - backend, emptySet<String>(), "in filter-rules.json but not in backend common.yml")
    }

    @Test
    fun checkOrderMatchesTheBackend() {
        // Copied from MessageClass.CHECK_ORDER (R-012-2).
        assertEquals(
            listOf("OTP", "INVESTMENT_CONFIRMATION", "PROMO", "FAILED_TXN", "MANDATE_REMINDER", "BALANCE_ONLY", "STATEMENT", "TRANSACTION"),
            FilterRules.load().checkOrder,
        )
    }
}
