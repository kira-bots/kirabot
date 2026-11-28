package dev.kira.testing.fixtures

import dev.kira.core.logging.LogRedactor

/**
 * Provider fixture sanitizer (T-R1-CI-03) and WER scorer (T-R1-QA-03) shared across eval suites.
 */
object FixtureSanitizer {
    private val ORG_HEADER = Regex("""(?i)(openai-organization|x-request-id|anthropic-organization-id)\s*[:=]\s*\S+""")

    fun sanitize(raw: String): String {
        val redacted = LogRedactor.redact(raw)
        return ORG_HEADER.replace(redacted, "$1: [REDACTED_ORG]")
    }
}

/** Word Error Rate (Levenshtein distance on normalized word tokens) for bilingual EN/AR voice eval (T-R1-QA-03). */
object WordErrorRate {
    fun compute(reference: String, hypothesis: String): Double {
        val ref = tokenize(reference)
        val hyp = tokenize(hypothesis)
        if (ref.isEmpty()) return if (hyp.isEmpty()) 0.0 else 1.0
        val dp = Array(ref.size + 1) { IntArray(hyp.size + 1) }
        for (i in 0..ref.size) dp[i][0] = i
        for (j in 0..hyp.size) dp[0][j] = j
        for (i in 1..ref.size) {
            for (j in 1..hyp.size) {
                val cost = if (ref[i - 1] == hyp[j - 1]) 0 else 1
                dp[i][j] = minOf(dp[i - 1][j] + 1, dp[i][j - 1] + 1, dp[i - 1][j - 1] + cost)
            }
        }
        return dp[ref.size][hyp.size].toDouble() / ref.size.toDouble()
    }

    private fun tokenize(text: String): List<String> =
        dev.kira.core.common.ArabicNormalizer.normalizeText(text)
            .split(Regex("\\s+"))
            .filter { it.isNotBlank() }
}
