package `in`.moonman.hishaab.sync.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** The shared filter vectors (SPEC §4.3), read from the backend's contract folder. */
object FilterVectors {
    data class Vector(
        val name: String,
        val sender: String,
        val body: String,
        val expectedDecision: Decision,
        val expectedReason: DropReason?,
        val backendClass: String,
    ) {
        val sms get() = InboxSms(sender, body, 1_763_400_000_000L)
        override fun toString() = name
    }

    private val root: JsonObject by lazy {
        Json.parseToJsonElement(
            checkNotNull(FilterVectors::class.java.getResource("/contract/sms-filter-vectors.json")) {
                "sms-filter-vectors.json not on the test classpath"
            }.readText(),
        ).jsonObject
    }

    val tickedSenders: Set<String> by lazy { root.getValue("tickedSenders").jsonArray.map { it.jsonPrimitive.content }.toSet() }
    val serverAllowlist: List<String> by lazy { root.getValue("serverAllowlist").jsonArray.map { it.jsonPrimitive.content } }

    val all: List<Vector> by lazy {
        root.getValue("vectors").jsonArray.map { e ->
            val o = e.jsonObject
            val reason = o.getValue("expectedReason")
            Vector(
                name = o.getValue("name").jsonPrimitive.content,
                sender = o.getValue("sender").jsonPrimitive.content,
                body = o.getValue("body").jsonPrimitive.content,
                expectedDecision = Decision.valueOf(o.getValue("expectedDecision").jsonPrimitive.content),
                expectedReason = if (reason is JsonNull) null else DropReason.valueOf(reason.jsonPrimitive.content),
                backendClass = o.getValue("backendClass").jsonPrimitive.content,
            )
        }
    }
}
