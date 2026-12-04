package `in`.moonman.hishaab.sync.core

/**
 * The stable middle part of an Indian commercial SMS header (SPEC §4.2, R-M020-2):
 * `AX-AXISBK-S` → `AXISBK`, `JD-SBIINB` → `SBIINB`, bare `AXISBK` → `AXISBK`.
 * Phone numbers, short numeric codes and anything else → null.
 *
 * Kept identical to the backend's `in.moonman.hishaab.shared.SenderIds` (same pattern, same
 * Java-whitespace strip, same root-locale uppercase); the tests copy the backend's cases.
 */
object SenderIds {
    private val HEADER = Regex("^(?:[A-Z0-9]{2}-)?([A-Z]{3,8})(?:-[A-Z])?$")

    fun middlePart(sender: String): String? {
        // Java's String.strip() trims Character.isWhitespace; Kotlin's trim() would also trim NBSP.
        val s = sender.trim { Character.isWhitespace(it) }.uppercase()
        return HEADER.matchEntire(s)?.groupValues?.get(1)
    }
}
