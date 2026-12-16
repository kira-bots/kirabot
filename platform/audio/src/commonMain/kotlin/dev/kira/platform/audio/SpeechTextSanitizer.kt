package dev.kira.platform.audio

/** Strips Markdown syntax and citation brackets so OS text-to-speech reads replies naturally. */
object SpeechTextSanitizer {
    private val fencedCode = Regex("```[\\s\\S]*?```")
    private val inlineCode = Regex("`([^`]+)`")
    private val markdownLink = Regex("\\[([^\\]]+)]\\([^)]+\\)")
    private val citationTag = Regex("\\[(?:mem|doc|web):[^\\]]+]")
    private val formatting = Regex("[*_~#>]+")
    private val multiSpace = Regex("\\s+")

    fun cleanForSpeech(markdown: String, maxChars: Int = 3_500): String =
        markdown
            .replace(fencedCode, " code block. ")
            .replace(inlineCode, "$1")
            .replace(markdownLink, "$1")
            .replace(citationTag, "")
            .replace(formatting, " ")
            .replace(multiSpace, " ")
            .trim()
            .take(maxChars)
}
