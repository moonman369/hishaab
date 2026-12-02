package `in`.moonman.hishaab.sync.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * Android compiles regexes with ICU, which is stricter than the JVM these tests run on: a bare `}` (or a `{` that is
 * not a quantifier) is a syntax error there, so a pattern can pass every JVM test and still crash on the phone.
 * Found on a device on 2026-12-02 (`FRAGMENT_REF` made every bridge call that loads the rules fail).
 */
class AndroidRegexCompatTest {
    private val quantifier = Regex("""\{\d+(,\d*)?\}""")
    private val fragmentRef = Regex("""\{\{[a-z_]+\}\}""")

    private fun bareBraces(pattern: String): Boolean {
        val stripped = pattern
            .replace(Regex("""\\."""), "") // escaped characters, including \{ and \}
            .replace(fragmentRef, "")      // {{fragment}} placeholders are expanded before compiling
            .replace(quantifier, "")
        return '{' in stripped || '}' in stripped
    }

    @Test
    fun `filter-rules json patterns have no bare braces`() {
        val text = checkNotNull(javaClass.getResourceAsStream("/filter-rules.json")).use { it.readBytes().toString(Charsets.UTF_8) }
        val bad = mutableListOf<String>()
        fun walk(e: JsonElement, path: String) {
            when (e) {
                is JsonObject -> e.forEach { (k, v) -> walk(v, "$path.$k") }
                is JsonArray -> e.forEachIndexed { i, v -> walk(v, "$path[$i]") }
                is JsonPrimitive -> if (e.isString && bareBraces(e.content)) bad += "$path: ${e.content}"
            }
        }
        walk(Json.parseToJsonElement(text), "$")
        assertTrue(bad.isEmpty(), "patterns Android would reject:\n" + bad.joinToString("\n"))
    }

    @Test
    fun `Regex literals in sync-core sources have no bare braces`() {
        val raw = Regex("Regex\\(\"\"\"(.*?)\"\"\"")
        val plain = Regex("Regex\\(\"((?:[^\"\\\\]|\\\\.)*)\"")
        val files = File("src/main/kotlin").walkTopDown().filter { it.extension == "kt" }.toList()
        assertTrue(files.isNotEmpty(), "no sources found; run from the sync-core directory")
        val bad = files.flatMap { f ->
            val src = f.readText()
            val patterns = raw.findAll(src).map { it.groupValues[1] } +
                plain.findAll(src).map { it.groupValues[1].replace("\\\\", "\\") } // undo Kotlin string escaping
            patterns.filter(::bareBraces).map { "${f.name}: $it" }.toList()
        }
        assertTrue(bad.isEmpty(), "Regex literals Android would reject:\n" + bad.joinToString("\n"))
    }
}
