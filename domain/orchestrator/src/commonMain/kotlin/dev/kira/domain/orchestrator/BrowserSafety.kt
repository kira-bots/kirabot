package dev.kira.domain.orchestrator

import dev.kira.core.common.ArabicNormalizer
import dev.kira.core.net.AddressClass
import dev.kira.core.net.AddressClassifier
import dev.kira.core.net.IpAddress
import dev.kira.core.net.Origin

/** Outcome of validating a URL for the live browser. */
sealed interface BrowserUrlCheck {
    data class Allowed(val normalizedUrl: String, val origin: Origin) : BrowserUrlCheck

    data class Blocked(val reason: String) : BrowserUrlCheck
}

/**
 * Deterministic HTTPS-only & SSRF URL guard for the live browser (Tier 1 on-device WebView/WKWebView).
 *
 * Strictly permits `https://` to public hosts only, blocking `http://`, `file://`, `javascript:`,
 * `data:`, `chrome://`, `about:`, loopback, RFC1918, CGNAT, link-local (`169.254.169.254`),
 * unique-local IPv6, `.local`, `.internal`, `.home.arpa`, `.lan`, single-label hosts, and
 * non-canonical numeric/obfuscated IP forms.
 */
object BrowserUrlGuard {
    private val CONTROL_CHARS = Regex("""[\u0000-\u001F\u007F]""")
    private val HEX_OR_DEC_LITERAL = Regex("""^(0x[0-9a-f]+|[0-9]+)$""", RegexOption.IGNORE_CASE)

    fun validate(rawUrl: String): BrowserUrlCheck {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return BrowserUrlCheck.Blocked("URL is empty")
        if (CONTROL_CHARS.containsMatchIn(trimmed) || trimmed.any { it.isWhitespace() }) {
            return BrowserUrlCheck.Blocked("URL contains control characters or whitespace")
        }

        val schemeSep = trimmed.indexOf(':')
        if (schemeSep <= 0) return BrowserUrlCheck.Blocked("URL must include https:// scheme")
        val rawScheme = trimmed.substring(0, schemeSep).lowercase()
        if (rawScheme != "https") {
            return BrowserUrlCheck.Blocked("Blocked non-HTTPS scheme: $rawScheme")
        }
        if (!trimmed.startsWith("https://", ignoreCase = true)) {
            return BrowserUrlCheck.Blocked("URL must start with https://")
        }

        // Reject backslash authority confusion (e.g. https://127.0.0.1\@example.com).
        val afterScheme = trimmed.substring("https://".length)
        val authority = afterScheme.substringBefore('/').substringBefore('?').substringBefore('#')
        if ('\\' in authority) {
            return BrowserUrlCheck.Blocked("URL authority contains disallowed backslash")
        }
        if ('@' in authority) {
            return BrowserUrlCheck.Blocked("URLs with embedded credentials are not allowed")
        }

        val origin = Origin.parse(trimmed)
            ?: return BrowserUrlCheck.Blocked("Malformed URL")
        if (origin.scheme != "https") {
            return BrowserUrlCheck.Blocked("Blocked non-HTTPS scheme: ${origin.scheme}")
        }

        val host = origin.host
        val literal = IpAddress.parse(host)
        if (literal != null) {
            val addrClass = AddressClassifier.classify(literal)
            if (addrClass != AddressClass.PUBLIC) {
                return BrowserUrlCheck.Blocked("Blocked non-public IP address ($addrClass): $host")
            }
            return BrowserUrlCheck.Allowed(trimmed, origin)
        }

        blockedHostReason(host)?.let { reason ->
            return BrowserUrlCheck.Blocked("Blocked host ($reason): $host")
        }
        return BrowserUrlCheck.Allowed(trimmed, origin)
    }

    fun isAllowed(rawUrl: String): Boolean = validate(rawUrl) is BrowserUrlCheck.Allowed

    private fun blockedHostReason(host: String): String? = when {
        host.isEmpty() -> "empty host"
        host == "localhost" || host.endsWith(".localhost") -> "localhost"
        host.endsWith(".local") -> "mDNS .local host"
        host.endsWith(".internal") -> "internal host"
        host.endsWith(".home.arpa") || host.endsWith(".lan") -> "local-network host"
        '.' !in host -> "single-label host"
        HEX_OR_DEC_LITERAL.matches(host) -> "non-canonical numeric host"
        host.split('.').all { label -> label.isNotEmpty() && HEX_OR_DEC_LITERAL.matches(label) } ->
            "non-canonical numeric IPv4 host"
        host.substringAfterLast('.').let { tld -> tld.all { it.isDigit() } || tld.startsWith("0x") } ->
            "numeric TLD host"
        else -> null
    }
}

/** Result of classifying a live browser action for HITL approval and user takeover safety. */
data class BrowserActionClassification(
    val requiresCommitApproval: Boolean,
    val requiresUserTakeover: Boolean,
    val reason: String? = null,
)

/**
 * Deterministic EN + AR irreversible-action and sensitive-field classifier for live browser control.
 *
 * Runs as Kotlin defense-in-depth alongside the in-page JS detector so irreversible actions
 * (posting, purchasing, deleting, confirming, submitting) and password/card inputs can NEVER
 * execute silently through `browser_interact`.
 */
object BrowserActionClassifier {
    private val EN_IRREVERSIBLE_REGEX = Regex(
        """\b(post|publish|tweet|reply|send|buy|pay|place\s+order|checkout|check\s+out|purchase|confirm|delete|remove|authorize|subscribe|transfer|book|submit)\b""",
        RegexOption.IGNORE_CASE,
    )

    private val AR_IRREVERSIBLE_TERMS = listOf(
        "نشر",
        "تغريد",
        "إرسال",
        "ارسال",
        "شراء",
        "دفع",
        "تأكيد",
        "تاكيد",
        "حذف",
        "موافقة",
        "موافقه",
        "إتمام الشراء",
        "اتمام الشراء",
        "طلب",
    ).map { ArabicNormalizer.normalizeText(it) }.distinct()

    private val SENSITIVE_INPUT_TYPES = setOf(
        "password",
        "cc-number",
        "cc-csc",
        "cc-exp",
        "cc-exp-month",
        "cc-exp-year",
        "current-password",
        "new-password",
        "one-time-code",
    )

    private val EN_SENSITIVE_LABEL_REGEX = Regex(
        """\b(password|passcode|pin\s*code|cvv|cvc|security\s*code|card\s*number|credit\s*card|debit\s*card|one[\s-]*time[\s-]*code|otp|verification\s*code)\b""",
        RegexOption.IGNORE_CASE,
    )

    private val AR_SENSITIVE_TERMS = listOf(
        "كلمة المرور",
        "كلمه المرور",
        "كلمة السر",
        "كلمه السر",
        "رقم البطاقة",
        "رقم البطاقه",
        "بطاقة ائتمان",
        "بطاقه ائتمان",
        "رمز التحقق",
        "رمز الامان",
        "رمز الأمان",
    ).map { ArabicNormalizer.normalizeText(it) }.distinct()

    fun isIrreversibleLabel(label: String): Boolean {
        val trimmed = label.trim()
        if (trimmed.isEmpty()) return false
        if (EN_IRREVERSIBLE_REGEX.containsMatchIn(trimmed)) return true
        val normAr = ArabicNormalizer.normalizeText(trimmed)
        return AR_IRREVERSIBLE_TERMS.any { term -> term in normAr }
    }

    fun isSensitiveElement(element: BrowserRefElement): Boolean {
        if (element.sensitive) return true
        val inputType = element.inputType?.trim()?.lowercase().orEmpty()
        if (inputType in SENSITIVE_INPUT_TYPES) return true
        val label = element.label.trim()
        if (label.isEmpty()) return false
        if (EN_SENSITIVE_LABEL_REGEX.containsMatchIn(label)) return true
        val normAr = ArabicNormalizer.normalizeText(label)
        return AR_SENSITIVE_TERMS.any { term -> term in normAr }
    }

    fun isIrreversibleElement(element: BrowserRefElement): Boolean {
        if (element.irreversibleHint) return true
        if (element.inputType.equals("submit", ignoreCase = true)) return true
        return isIrreversibleLabel(element.label)
    }

    /** Enriches every snapshot element with Kotlin-side redaction & irreversible hints as defense-in-depth. */
    fun enrichSnapshot(snapshot: BrowserPageSnapshot): BrowserPageSnapshot {
        var hasPassword = snapshot.hasPasswordField
        var hasPayment = snapshot.hasPaymentField
        val enrichedElements = snapshot.elements.map { el ->
            val sensitive = isSensitiveElement(el)
            val irreversible = isIrreversibleElement(el)
            if (el.inputType.equals("password", ignoreCase = true)) hasPassword = true
            if (sensitive && (el.inputType?.startsWith("cc-", ignoreCase = true) == true ||
                    el.label.contains("card", ignoreCase = true) ||
                    el.label.contains("cvv", ignoreCase = true) ||
                    el.label.contains("بطاقة") ||
                    el.label.contains("بطاقه"))
            ) {
                hasPayment = true
            }
            el.copy(
                sensitive = sensitive,
                valuePreview = if (sensitive) "[REDACTED]" else el.valuePreview,
                irreversibleHint = irreversible,
            )
        }
        return snapshot.copy(
            elements = enrichedElements,
            hasPasswordField = hasPassword,
            hasPaymentField = hasPayment,
        )
    }

    /**
     * Classifies a `browser_interact` action against the current [snapshot] and [targetElement].
     *
     * Rules:
     * - Any target element marked `irreversibleHint`, matching EN/AR irreversible labels, `type=submit`,
     *   `sensitive` (password/card/OTP), `Type(submit=true)`, or `privateDataAccessed == true` (on non-scroll actions)
     *   forces `requiresCommitApproval = true` (`ProposedEffect("browser.commit")`).
     * - Pages with `hasPasswordField` or `hasPaymentField` require user takeover for non-scroll interactions
     *   that did not already escalate to `browser.commit`.
     */
    fun classify(
        action: BrowserAction,
        targetElement: BrowserRefElement?,
        snapshot: BrowserPageSnapshot?,
        privateDataAccessed: Boolean,
    ): BrowserActionClassification {
        if (action is BrowserAction.Scroll || action is BrowserAction.Wait || action is BrowserAction.Focus) {
            return BrowserActionClassification(requiresCommitApproval = false, requiresUserTakeover = false)
        }

        if (action is BrowserAction.PressKey) {
            val k = action.key.trim().lowercase()
            if (k in setOf("escape", "tab", "arrowdown", "arrowup", "arrowleft", "arrowright", "home", "end", "pageup", "pagedown")) {
                return BrowserActionClassification(requiresCommitApproval = false, requiresUserTakeover = false)
            }
            if (k == "enter" || k.endsWith("+enter")) {
                val isSearch = targetElement?.role.equals("searchbox", ignoreCase = true) ||
                    targetElement?.inputType.equals("search", ignoreCase = true)
                if (!isSearch) {
                    return BrowserActionClassification(
                        requiresCommitApproval = true,
                        requiresUserTakeover = false,
                        reason = "Pressing '${action.key}' may submit or publish a form",
                    )
                }
            }
        }

        if (targetElement != null && isSensitiveElement(targetElement)) {
            return BrowserActionClassification(
                requiresCommitApproval = true,
                requiresUserTakeover = true,
                reason = "Target element '${targetElement.label.ifBlank { targetElement.ref }}' is a sensitive credential or payment field",
            )
        }

        if (targetElement != null && isIrreversibleElement(targetElement)) {
            return BrowserActionClassification(
                requiresCommitApproval = true,
                requiresUserTakeover = false,
                reason = "Target element '${targetElement.label.ifBlank { targetElement.ref }}' is an irreversible or form-submission action",
            )
        }

        if (action is BrowserAction.Type && action.submit) {
            return BrowserActionClassification(
                requiresCommitApproval = true,
                requiresUserTakeover = false,
                reason = "Typing with submit=true triggers form submission",
            )
        }

        if (action is BrowserAction.PressEnter) {
            val isSearch = targetElement?.role.equals("searchbox", ignoreCase = true) ||
                targetElement?.inputType.equals("search", ignoreCase = true)
            if (!isSearch) {
                return BrowserActionClassification(
                    requiresCommitApproval = true,
                    requiresUserTakeover = false,
                    reason = "Pressing Enter on a non-search input may submit a form",
                )
            }
        }

        if (privateDataAccessed) {
            return BrowserActionClassification(
                requiresCommitApproval = true,
                requiresUserTakeover = false,
                reason = "Private user data was accessed earlier in this run; explicit approval is required before interacting with external sites",
            )
        }

        if (snapshot != null && (snapshot.hasPasswordField || snapshot.hasPaymentField)) {
            return BrowserActionClassification(
                requiresCommitApproval = false,
                requiresUserTakeover = true,
                reason = if (snapshot.hasPaymentField) {
                    "Page contains a payment field; user takeover is required"
                } else {
                    "Page contains a password field; user takeover is required"
                },
            )
        }

        return BrowserActionClassification(requiresCommitApproval = false, requiresUserTakeover = false)
    }
}
