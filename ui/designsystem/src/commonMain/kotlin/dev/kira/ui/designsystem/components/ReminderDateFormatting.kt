package dev.kira.ui.designsystem.components

/**
 * Formats a date label and time label with Kira's canonical middot separator
 * (e.g. `"Apr 20, 2026 · 09:00"` or `"2026-04-20 · 09:00"`).
 */
fun formatReminderDueLabel(dateLabel: String, timeLabel: String): String =
    "$dateLabel · $timeLabel"

/**
 * Normalizes raw reminder due timestamps (such as `"2026-04-20T09:00:00"`, `"2026-04-20 09:00"`,
 * `"2026-04-20T09:00:00Z"`, or `"2026-04-20 · 09:00"`) so date and time always render with
 * the canonical `"YYYY-MM-DD · HH:mm"` separator.
 */
fun normalizeReminderDueString(raw: String): String {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return trimmed
    val match = ISO_DATE_TIME_REGEX.matchEntire(trimmed)
    if (match != null) {
        return formatReminderDueLabel(match.groupValues[1], match.groupValues[2])
    }
    return trimmed
}

private val ISO_DATE_TIME_REGEX =
    Regex("""^(\d{4}-\d{2}-\d{2})[T\s·]+(\d{2}:\d{2})(?::\d{2}(?:\.\d+)?)?(?:Z|[+-]\d{2}:?\d{2})?$""")
