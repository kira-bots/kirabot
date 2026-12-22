package dev.kira.domain.orchestrator

import dev.kira.core.model.ChatId
import dev.kira.core.model.Outcome
import dev.kira.core.model.SpaceId
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/** Result returned by the runtime image-generation backend after storing the generated image encrypted. */
data class GeneratedImageToolResult(
    val sha256: String,
    val fileName: String,
    val mimeType: String,
    val modelLabel: String,
    val caption: String? = null,
)

/**
 * Built-in `image_generate` tool so any text/reasoning model (e.g. Gemini 4 Helium, DeepSeek)
 * can generate images using the user's configured Gemini image model (Nano Banana 3 / Imagen)
 * and display the generated image directly inline in the active assistant reply.
 */
class ImageGenerateTool(
    private val generate: suspend (
        spaceId: SpaceId,
        chatId: ChatId,
        assistantMessageId: String?,
        triggerMessageId: String?,
        prompt: String,
        aspectRatio: String?,
    ) -> Outcome<GeneratedImageToolResult>,
) : KiraTool {
    override val name = TOOL_NAME
    override val description =
        "Generate an original image using the user's configured image-generation model (such as Nano Banana 3 / Gemini Image) " +
            "and attach it directly inline in your reply. Use whenever the user asks to create, design, draw, or generate an image, icon, logo, or illustration."
    override val effectClass = EffectClass.LOCAL_WRITE
    override val scope = ToolScope.BASE
    override val inputSchema = buildJsonObject {
        put("type", "object")
        put(
            "properties",
            buildJsonObject {
                put(
                    "prompt",
                    buildJsonObject {
                        put("type", "string")
                        put("description", "Detailed visual description of the image to generate (subject, style, palette, composition)")
                    },
                )
                put(
                    "aspect_ratio",
                    buildJsonObject {
                        put("type", "string")
                        put("description", "Optional aspect ratio hint such as 1:1, 16:9, 9:16, 4:3")
                    },
                )
            },
        )
        put("required", JsonArray(listOf(JsonPrimitive("prompt"))))
    }

    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
        val prompt = args["prompt"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (prompt.isEmpty()) {
            return ToolOutcome.Error("invalid_args", "prompt is required")
        }
        val aspectRatio = args["aspect_ratio"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
        return when (val res = generate(ctx.spaceId, ctx.chatId, ctx.assistantMessageId, ctx.userMessageId, prompt, aspectRatio)) {
            is Outcome.Failure -> ToolOutcome.Error(
                code = res.error.messageKey,
                message = res.error.detail ?: "Image generation failed.",
                retryable = true,
            )
            is Outcome.Success -> {
                val r = res.value
                ToolOutcome.Result(
                    data = buildJsonObject {
                        put("attached_inline", true)
                        put("sha256", r.sha256)
                        put("file_name", r.fileName)
                        put("mime_type", r.mimeType)
                        put("model", r.modelLabel)
                        r.caption?.takeIf { it.isNotBlank() }?.let { put("caption", it) }
                    },
                    displayText = "Generated image (${r.fileName}, ${r.mimeType}) with ${r.modelLabel} and attached it inline to this reply.",
                )
            }
        }
    }

    companion object {
        const val TOOL_NAME = "image_generate"
    }
}
