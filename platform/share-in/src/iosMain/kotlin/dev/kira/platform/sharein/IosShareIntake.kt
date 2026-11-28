package dev.kira.platform.sharein

/** iOS share intake helper accepting forwarded URL/text payloads from iOS Share Extension or Universal Links (Issue #10). */
object IosShareIntake {
    fun submitSharedText(bridge: ShareIntakeBridge, text: String, subject: String? = null) {
        if (text.isNotBlank()) bridge.submit(SharedPayload.Text(text, subject))
    }
}
