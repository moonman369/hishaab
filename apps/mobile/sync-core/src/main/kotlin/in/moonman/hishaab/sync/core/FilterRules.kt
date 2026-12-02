package `in`.moonman.hishaab.sync.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * The upload-filter rules (`filter-rules.json`, SPEC §4.3 / SPEC-M021).
 *
 * The "backend" section is a verbatim copy of the backend classifier's `classify/common.yml` and is evaluated
 * exactly like the backend's `RuleBasedClassifier`: same text normalisation, `{{fragment}}` expansion, check
 * order and "every `all` found, no `none` found" matching. So [backendClassOf] predicts the class the server
 * will give a message. The "phone" section holds the phone-only extra drop wording.
 */
class FilterRules private constructor(
    val version: Int,
    val derivedFrom: String,
    val checkOrder: List<String>,
    private val backendRules: Map<String, List<Rule>>,
    internal val amount: Regex,
    internal val otpExtra: List<Rule>,
    internal val promoExtra: List<Rule>,
    internal val investmentWording: List<Regex>,
) {
    class Rule(val name: String, private val all: List<Regex>, private val none: List<Regex>) {
        fun matches(text: String): Boolean = all.all { it.containsMatchIn(text) } && none.none { it.containsMatchIn(text) }
    }

    /** The backend class and the rule that gave it (`UNKNOWN`/null when nothing matched), on normalised text. */
    internal data class Match(val messageClass: String, val ruleName: String?)

    internal fun backendMatch(normalised: String): Match {
        for (cls in checkOrder) {
            for (rule in backendRules[cls].orEmpty()) {
                if (rule.matches(normalised)) return Match(cls, rule.name)
            }
        }
        return Match(UNKNOWN, null)
    }

    /** The class the backend classifier would give this body. */
    fun backendClassOf(body: String): String = backendMatch(normalise(body)).messageClass

    companion object {
        const val UNKNOWN: String = "UNKNOWN"
        private const val RESOURCE = "/filter-rules.json"
        private val FRAGMENT_REF = Regex("""\{\{([a-z_]+)\}\}""") // braces escaped: Android's ICU regex rejects a bare '}'

        // Java's \s (ASCII whitespace) spelled out, so Android's ICU regex treats the text exactly like the server.
        private val WHITESPACE = Regex("[ \\t\\n\\u000B\\f\\r]+")

        /** Same as the backend: lowercase (root locale), whitespace runs → one space, stripped. Matching only. */
        fun normalise(body: String): String =
            WHITESPACE.replace(body.lowercase(), " ").trim { Character.isWhitespace(it) }

        fun load(): FilterRules {
            val text = checkNotNull(FilterRules::class.java.getResourceAsStream(RESOURCE)) { "$RESOURCE missing" }
                .use { it.readBytes().toString(Charsets.UTF_8) }
            return parse(text)
        }

        /** Fails fast on any malformed file (like the backend's loader). */
        fun parse(json: String): FilterRules {
            val root = Json.parseToJsonElement(json).jsonObject
            val backend = root.getValue("backend").jsonObject
            val fragments = backend.getValue("fragments").jsonObject.mapValues { it.value.jsonPrimitive.content }
            fun expand(regex: String, depth: Int = 0): String {
                require(depth <= 5) { "fragments nested too deeply (cycle?)" }
                return FRAGMENT_REF.replace(regex) { m ->
                    val f = requireNotNull(fragments[m.groupValues[1]]) { "unknown fragment '${m.groupValues[1]}'" }
                    expand(f, depth + 1)
                }
            }
            fun compile(regex: String) = Regex(expand(regex))
            fun rules(o: JsonObject?, key: String): List<Rule> =
                o?.get(key)?.jsonArray.orEmpty().map { r ->
                    val ro = r.jsonObject
                    Rule(
                        name = ro.getValue("name").jsonPrimitive.content,
                        all = ro.getValue("all").jsonArray.map { compile(it.jsonPrimitive.content) }.also { require(it.isNotEmpty()) },
                        none = ro["none"]?.jsonArray.orEmpty().map { compile(it.jsonPrimitive.content) },
                    )
                }

            val checkOrder = backend.getValue("checkOrder").jsonArray.map { it.jsonPrimitive.content }
            val classes = backend.getValue("classes").jsonObject
            require(classes.keys.all { it in checkOrder }) { "a class is missing from checkOrder" }
            val phone = root["phone"]?.jsonObject
            return FilterRules(
                version = root.getValue("version").jsonPrimitive.int,
                derivedFrom = root.getValue("derivedFrom").jsonPrimitive.content,
                checkOrder = checkOrder,
                backendRules = checkOrder.associateWith { rules(classes, it) },
                amount = compile(requireNotNull(fragments["amount"]) { "fragment 'amount' missing" }),
                otpExtra = rules(phone, "otpExtra"),
                promoExtra = rules(phone, "promoExtra"),
                investmentWording = phone?.get("investmentWording")?.jsonArray.orEmpty().map { compile(it.jsonPrimitive.content) },
            )
        }
    }
}
