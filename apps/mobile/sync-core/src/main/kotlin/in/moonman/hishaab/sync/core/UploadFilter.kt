package `in`.moonman.hishaab.sync.core

enum class Decision { UPLOAD, DROP }

enum class DropReason { NOT_A_SENDER_ID, NOT_TICKED, NOT_ON_SERVER_ALLOWLIST, OTP, PROMO, NO_MONEY, INVALID }

/**
 * @param rule which rule decided (R-M021-3), e.g. `OTP:otp-with-code` or `UPLOAD:TRANSACTION`.
 * @param backendClass the class the backend would give the message, when the content was looked at.
 */
data class FilterResult(val decision: Decision, val reason: DropReason?, val rule: String?, val backendClass: String? = null)

/**
 * Decides, message by message, what may leave the phone (SPEC-M021, H-2). A pure function of the message,
 * the rules, the ticked senders and the server allowlist (R-M021-1). First DROP wins; the end is UPLOAD.
 *
 * Safety (decision 2026-11-17, R-M021-6): a content drop (F5–F7) never applies to a message the backend
 * would class TRANSACTION, INVESTMENT_CONFIRMATION or FAILED_TXN. Backend OTP/PROMO drops are the backend's
 * own rules, which already refuse completed money movements; phone-only wording is checked only below that.
 */
class UploadFilter(private val rules: FilterRules, tickedSenders: Set<String>, serverAllowlist: List<String>) {
    private val ticked = tickedSenders.map { it.uppercase() }.toSet()
    private val allowAll = SERVER_ALLOW_ALL in serverAllowlist
    private val allowed = serverAllowlist.map { it.uppercase() }.toSet()

    fun decide(sms: InboxSms): FilterResult {
        // F1–F3: who sent it.
        val part = SenderIds.middlePart(sms.sender) ?: return drop(DropReason.NOT_A_SENDER_ID, "F1:not-a-header-id")
        if (part !in ticked) return drop(DropReason.NOT_TICKED, "F2:not-ticked") // R-M021-2: empty set drops all
        if (!allowAll && part !in allowed) return drop(DropReason.NOT_ON_SERVER_ALLOWLIST, "F3:not-on-server-allowlist")

        // F4: what the server would reject as INVALID_MESSAGE anyway.
        if (sms.body.length > MAX_BODY_CHARS || sms.body.indexOf('\u0000') >= 0 || sms.sender.indexOf('\u0000') >= 0 || sms.receivedAtMs <= 0) {
            return drop(DropReason.INVALID, "F4:server-would-reject")
        }

        // F5–F7: the content, on a normalised copy. The uploaded body stays the original (H-9).
        val text = FilterRules.normalise(sms.body)
        val backend = rules.backendMatch(text)
        val cls = backend.messageClass
        val counted = cls in COUNTED_BY_BACKEND

        if (cls == "OTP") return drop(DropReason.OTP, "OTP:${backend.ruleName}", cls)
        if (!counted) rules.otpExtra.firstOrNull { it.matches(text) }?.let { return drop(DropReason.OTP, "OTP:${it.name}", cls) }

        if (cls == "PROMO") return drop(DropReason.PROMO, "PROMO:${backend.ruleName}", cls)
        if (!counted) rules.promoExtra.firstOrNull { it.matches(text) }?.let { return drop(DropReason.PROMO, "PROMO:${it.name}", cls) }

        val hasAmount = rules.amount.containsMatchIn(text)
        val investmentWording = rules.investmentWording.isNotEmpty() && rules.investmentWording.all { it.containsMatchIn(text) }
        if (!counted && !hasAmount && !investmentWording) return drop(DropReason.NO_MONEY, "NO_MONEY:no-amount", cls)

        return FilterResult(Decision.UPLOAD, null, "UPLOAD:$cls", cls)
    }

    private fun drop(reason: DropReason, rule: String, backendClass: String? = null) =
        FilterResult(Decision.DROP, reason, rule, backendClass)

    companion object {
        const val SERVER_ALLOW_ALL: String = "*"
        /** The server's own limit (SmsIngestService.MAX_BODY_CHARS). */
        const val MAX_BODY_CHARS: Int = 10_000
        /** Classes the backend counts in totals or instalments: never dropped for their content. */
        val COUNTED_BY_BACKEND: Set<String> = setOf("TRANSACTION", "INVESTMENT_CONFIRMATION", "FAILED_TXN")
    }
}
