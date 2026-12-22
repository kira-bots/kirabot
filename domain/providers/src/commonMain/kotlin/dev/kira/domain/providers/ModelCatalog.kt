package dev.kira.domain.providers

import kotlinx.serialization.Serializable

/**
 * Signed model catalog schema v1 (T-R1-PROV-01, architecture §7.3, ADR-006).
 * Every model entry carries capabilities, pricing in integer micro-dollars per million tokens
 * (or per minute of audio), optional deprecation date, voice languages and an evidence date.
 */
@Serializable
data class ModelCatalog(
    val schemaVersion: Int,
    val version: String,
    val generatedAtEpochMillis: Long,
    val priceEvidenceDate: String,
    val models: List<CatalogModel>,
) {
    companion object {
        const val CURRENT_SCHEMA_VERSION: Int = 1

        /** Prices older than 45 days are labeled as estimates in the UI (architecture §7.3). */
        const val STALE_AFTER_MILLIS: Long = 45L * 24 * 60 * 60 * 1000
    }
}

@Serializable
data class CatalogModel(
    val id: String,
    val dialect: String,
    val displayName: String,
    val capabilities: CapabilitySet,
    val pricing: ModelPricing,
    val voiceLanguages: List<String> = emptyList(),
    val deprecatedAt: String? = null,
    val evidenceDate: String,
)

/**
 * Prices in integer micro-dollars (1 USD = 1_000_000 micros) per 1,000,000 tokens or per audio minute.
 * Integer arithmetic keeps cost accounting exact across platforms (architecture §7.5).
 */
@Serializable
data class ModelPricing(
    val inputMicrosPerMillion: Long,
    val cachedInputMicrosPerMillion: Long = 0,
    val cacheWriteMicrosPerMillion: Long = 0,
    val outputMicrosPerMillion: Long,
    val audioInputMicrosPerMinute: Long = 0,
    val audioOutputMicrosPerMinute: Long = 0,
    val imageOutputMicrosPerImage: Long = 0,
    val currency: String = "USD",
) {
    /** Approximate blended cost per million tokens (3:1 input:output) for auto-cheapest route ranking. */
    val rankingScore: Long get() = (inputMicrosPerMillion * 3 + outputMicrosPerMillion) / 4
}

/** Bundled fallback catalog shipped in the app binary (always available offline and if remote verification fails). */
object BundledCatalog {
    /** Epoch millis for 2026-11-28T00:00:00Z. */
    const val GENERATED_AT_MILLIS: Long = 1_795_824_000_000L
    const val EVIDENCE_DATE: String = "2026-11-28"
    const val LIVE_MODELS_EVIDENCE_DATE: String = "2026-11-30"
    const val GEMINI_EVIDENCE_DATE: String = "2026-12-01"
    const val PLANNER_EVIDENCE_DATE: String = "2026-12-02"
    const val QUALIFICATION_EVIDENCE_DATE: String = "2026-12-05"

    val default: ModelCatalog = ModelCatalog(
        schemaVersion = ModelCatalog.CURRENT_SCHEMA_VERSION,
        version = "2026.11.28-r1",
        generatedAtEpochMillis = GENERATED_AT_MILLIS,
        priceEvidenceDate = EVIDENCE_DATE,
        models = listOf(
            CatalogModel(
                id = "gpt-4.1",
                dialect = Dialect.OPENAI_RESPONSES.wire,
                displayName = "GPT-4.1",
                capabilities = CapabilitySet(
                    vision = true, pdf = true, tools = true, jsonSchema = true, webSearch = true,
                    promptCaching = true, contextWindow = 1_047_576, maxOutputTokens = 32_768,
                ),
                pricing = ModelPricing(
                    inputMicrosPerMillion = 2_000_000,
                    cachedInputMicrosPerMillion = 500_000,
                    outputMicrosPerMillion = 8_000_000,
                ),
                evidenceDate = EVIDENCE_DATE,
            ),
            CatalogModel(
                id = "gpt-4.1-mini",
                dialect = Dialect.OPENAI_RESPONSES.wire,
                displayName = "GPT-4.1 mini",
                capabilities = CapabilitySet(
                    vision = true, pdf = true, tools = true, jsonSchema = true, webSearch = true,
                    promptCaching = true, contextWindow = 1_047_576, maxOutputTokens = 32_768,
                ),
                pricing = ModelPricing(
                    inputMicrosPerMillion = 400_000,
                    cachedInputMicrosPerMillion = 100_000,
                    outputMicrosPerMillion = 1_600_000,
                ),
                evidenceDate = EVIDENCE_DATE,
            ),
            // The two models the live OpenAI suite runs on. Without entries their calls were recorded at $0 as
            // estimates. Prices and limits from developers.openai.com/api/docs/pricing and the model pages, read
            // 2026-11-30; OpenAI lists both as deprecated but gives no shutdown date, so deprecatedAt stays unset.
            CatalogModel(
                id = "gpt-4o-mini",
                dialect = Dialect.OPENAI_RESPONSES.wire,
                displayName = "GPT-4o mini",
                capabilities = CapabilitySet(
                    vision = true, pdf = true, tools = true, jsonSchema = true, webSearch = true,
                    promptCaching = true, contextWindow = 128_000, maxOutputTokens = 16_384,
                ),
                pricing = ModelPricing(
                    inputMicrosPerMillion = 150_000,
                    cachedInputMicrosPerMillion = 75_000,
                    outputMicrosPerMillion = 600_000,
                ),
                evidenceDate = LIVE_MODELS_EVIDENCE_DATE,
            ),
            CatalogModel(
                id = "gpt-5-nano",
                dialect = Dialect.OPENAI_RESPONSES.wire,
                displayName = "GPT-5 nano",
                capabilities = CapabilitySet(
                    vision = true, pdf = true, tools = true, jsonSchema = true,
                    promptCaching = true, contextWindow = 400_000, maxOutputTokens = 128_000,
                ),
                pricing = ModelPricing(
                    inputMicrosPerMillion = 50_000,
                    cachedInputMicrosPerMillion = 5_000,
                    outputMicrosPerMillion = 400_000,
                ),
                evidenceDate = LIVE_MODELS_EVIDENCE_DATE,
            ),
            // Offered by the model picker; without entries their calls were billed at $0 (live OpenAI qualification
            // 2026-12-05). Standard-tier prices and limits from developers.openai.com/api/docs/pricing and the model
            // pages, read QUALIFICATION_EVIDENCE_DATE; OpenAI lists both as deprecated with no shutdown date.
            CatalogModel(
                id = "gpt-4o",
                dialect = Dialect.OPENAI_RESPONSES.wire,
                displayName = "GPT-4o",
                capabilities = CapabilitySet(
                    vision = true, pdf = true, tools = true, jsonSchema = true, webSearch = true,
                    promptCaching = true, contextWindow = 128_000, maxOutputTokens = 16_384,
                ),
                pricing = ModelPricing(
                    inputMicrosPerMillion = 2_500_000,
                    cachedInputMicrosPerMillion = 1_250_000,
                    outputMicrosPerMillion = 10_000_000,
                ),
                evidenceDate = QUALIFICATION_EVIDENCE_DATE,
            ),
            CatalogModel(
                id = "gpt-5-mini",
                dialect = Dialect.OPENAI_RESPONSES.wire,
                displayName = "GPT-5 mini",
                capabilities = CapabilitySet(
                    vision = true, pdf = true, tools = true, jsonSchema = true,
                    promptCaching = true, contextWindow = 400_000, maxOutputTokens = 128_000,
                ),
                pricing = ModelPricing(
                    inputMicrosPerMillion = 250_000,
                    cachedInputMicrosPerMillion = 25_000,
                    outputMicrosPerMillion = 2_000_000,
                ),
                evidenceDate = QUALIFICATION_EVIDENCE_DATE,
            ),
            // The T1 planner's model on OpenAI accounts (DecisionProfiles.OPENAI_RESPONSES). Standard-tier prices, limits and
            // reasoning efforts (none by default) from developers.openai.com/api/docs/pricing and the model page, read
            // PLANNER_EVIDENCE_DATE. The page lists text and image input; PDF is not listed, so pdf stays false.
            CatalogModel(
                id = "gpt-5.4-mini",
                dialect = Dialect.OPENAI_RESPONSES.wire,
                displayName = "GPT-5.4 mini",
                capabilities = CapabilitySet(
                    vision = true, tools = true, jsonSchema = true, webSearch = true,
                    promptCaching = true, reasoning = true, contextWindow = 400_000, maxOutputTokens = 128_000,
                ),
                pricing = ModelPricing(
                    inputMicrosPerMillion = 750_000,
                    cachedInputMicrosPerMillion = 75_000,
                    outputMicrosPerMillion = 4_500_000,
                ),
                evidenceDate = PLANNER_EVIDENCE_DATE,
            ),
            CatalogModel(
                id = "gpt-4o-mini-transcribe",
                dialect = Dialect.OPENAI_RESPONSES.wire,
                displayName = "GPT-4o mini Transcribe",
                capabilities = CapabilitySet(audioIn = true, contextWindow = 16_000, maxOutputTokens = 2_000),
                pricing = ModelPricing(
                    inputMicrosPerMillion = 1_250_000,
                    outputMicrosPerMillion = 5_000_000,
                    audioInputMicrosPerMinute = 3_000,
                ),
                voiceLanguages = listOf("en", "ar"),
                evidenceDate = EVIDENCE_DATE,
            ),
            CatalogModel(
                id = "gpt-realtime-mini",
                dialect = Dialect.OPENAI_RESPONSES.wire,
                displayName = "GPT Realtime mini",
                capabilities = CapabilitySet(
                    tools = true, audioIn = true, audioOut = true, contextWindow = 32_000, maxOutputTokens = 4_096,
                ),
                pricing = ModelPricing(
                    inputMicrosPerMillion = 600_000,
                    outputMicrosPerMillion = 2_400_000,
                    audioInputMicrosPerMinute = 10_000,
                    audioOutputMicrosPerMinute = 20_000,
                ),
                voiceLanguages = listOf("en", "ar"),
                evidenceDate = EVIDENCE_DATE,
            ),
            CatalogModel(
                id = "text-embedding-3-small",
                dialect = Dialect.OPENAI_RESPONSES.wire,
                displayName = "text-embedding-3-small",
                capabilities = CapabilitySet(embeddings = true, contextWindow = 8_191, maxOutputTokens = 0),
                pricing = ModelPricing(inputMicrosPerMillion = 20_000, outputMicrosPerMillion = 0),
                evidenceDate = EVIDENCE_DATE,
            ),
            CatalogModel(
                id = "claude-sonnet-4-5",
                dialect = Dialect.ANTHROPIC_MESSAGES.wire,
                displayName = "Claude Sonnet 4.5",
                capabilities = CapabilitySet(
                    vision = true, pdf = true, tools = true, jsonSchema = true, webSearch = true,
                    promptCaching = true, reasoning = true, contextWindow = 200_000, maxOutputTokens = 64_000,
                ),
                pricing = ModelPricing(
                    inputMicrosPerMillion = 3_000_000,
                    cachedInputMicrosPerMillion = 300_000,
                    cacheWriteMicrosPerMillion = 3_750_000,
                    outputMicrosPerMillion = 15_000_000,
                ),
                evidenceDate = EVIDENCE_DATE,
            ),
            CatalogModel(
                id = "claude-haiku-4-5",
                dialect = Dialect.ANTHROPIC_MESSAGES.wire,
                displayName = "Claude Haiku 4.5",
                capabilities = CapabilitySet(
                    vision = true, pdf = true, tools = true, jsonSchema = true, webSearch = true,
                    promptCaching = true, contextWindow = 200_000, maxOutputTokens = 64_000,
                ),
                pricing = ModelPricing(
                    inputMicrosPerMillion = 800_000,
                    cachedInputMicrosPerMillion = 80_000,
                    cacheWriteMicrosPerMillion = 1_000_000,
                    outputMicrosPerMillion = 4_000_000,
                ),
                evidenceDate = EVIDENCE_DATE,
            ),
            // Google limits the 2.5 models to existing users; a new key gets 404 for gemini-2.5-flash and
            // gemini-2.5-flash-lite (live smoke, 2026-12-01). Models, limits and prices from ai.google.dev/gemini-api/docs/models
            // and /pricing on GEMINI_EVIDENCE_DATE (paid tier, standard; all three also have a free tier).
            CatalogModel(
                id = "gemini-4-hydrogen",
                dialect = Dialect.GEMINI.wire,
                displayName = "Gemini 4 Hydrogen",
                capabilities = CapabilitySet(
                    vision = true, pdf = true, tools = true, audioIn = true, jsonSchema = true,
                    webSearch = true, promptCaching = true, reasoning = true,
                    contextWindow = 1_048_576, maxOutputTokens = 65_536,
                ),
                // Implicit caching only.
                pricing = ModelPricing(
                    inputMicrosPerMillion = 1_500_000,
                    cachedInputMicrosPerMillion = 75_000,
                    outputMicrosPerMillion = 7_500_000,
                ),
                evidenceDate = GEMINI_EVIDENCE_DATE,
            ),
            CatalogModel(
                id = "gemini-3.8-flash",
                dialect = Dialect.GEMINI.wire,
                displayName = "Gemini 3.8 Flash",
                capabilities = CapabilitySet(
                    vision = true, pdf = true, tools = true, audioIn = true, jsonSchema = true,
                    webSearch = true, promptCaching = true, reasoning = true,
                    contextWindow = 1_048_576, maxOutputTokens = 65_536,
                ),
                // Through 2026-12-31; Google lists double these prices from 2027-01-01.
                pricing = ModelPricing(
                    inputMicrosPerMillion = 750_000,
                    cachedInputMicrosPerMillion = 75_000,
                    outputMicrosPerMillion = 3_750_000,
                ),
                evidenceDate = GEMINI_EVIDENCE_DATE,
            ),
            CatalogModel(
                id = "gemini-3.5-flash-lite",
                dialect = Dialect.GEMINI.wire,
                displayName = "Gemini 3.5 Flash-Lite",
                capabilities = CapabilitySet(
                    vision = true, pdf = true, tools = true, audioIn = true, jsonSchema = true,
                    webSearch = true, promptCaching = true, reasoning = true,
                    contextWindow = 1_048_576, maxOutputTokens = 65_536,
                ),
                pricing = ModelPricing(
                    inputMicrosPerMillion = 300_000,
                    cachedInputMicrosPerMillion = 30_000,
                    outputMicrosPerMillion = 2_500_000,
                ),
                evidenceDate = GEMINI_EVIDENCE_DATE,
            ),
            CatalogModel(
                id = "gemini-4-helium",
                dialect = Dialect.GEMINI.wire,
                displayName = "Gemini 4 Helium",
                capabilities = CapabilitySet(
                    vision = true, pdf = true, tools = true, audioIn = true, jsonSchema = true,
                    webSearch = true, promptCaching = true, reasoning = true,
                    contextWindow = 1_048_576, maxOutputTokens = 65_536,
                ),
                pricing = ModelPricing(
                    inputMicrosPerMillion = 1_250_000,
                    cachedInputMicrosPerMillion = 62_500,
                    outputMicrosPerMillion = 5_000_000,
                ),
                evidenceDate = GEMINI_EVIDENCE_DATE,
            ),
            CatalogModel(
                id = "gemini-nano-banana-3",
                dialect = Dialect.GEMINI.wire,
                displayName = "Nano Banana 3",
                capabilities = CapabilitySet(
                    vision = true, imageOut = true, tools = false,
                    contextWindow = 32_768, maxOutputTokens = 8_192,
                ),
                pricing = ModelPricing(
                    inputMicrosPerMillion = 300_000,
                    outputMicrosPerMillion = 30_000_000,
                    imageOutputMicrosPerImage = 39_000,
                ),
                evidenceDate = "2026-12-22",
            ),
            CatalogModel(
                id = "gemini-2.5-flash-image-preview",
                dialect = Dialect.GEMINI.wire,
                displayName = "Gemini 2.5 Flash Image",
                capabilities = CapabilitySet(
                    vision = true, imageOut = true, tools = false,
                    contextWindow = 32_768, maxOutputTokens = 8_192,
                ),
                pricing = ModelPricing(
                    inputMicrosPerMillion = 300_000,
                    outputMicrosPerMillion = 30_000_000,
                    imageOutputMicrosPerImage = 39_000,
                ),
                evidenceDate = "2026-12-22",
            ),
            CatalogModel(
                id = "gemini-2.0-flash-preview-image-generation",
                dialect = Dialect.GEMINI.wire,
                displayName = "Gemini 2.0 Flash Image",
                capabilities = CapabilitySet(
                    vision = true, imageOut = true, tools = false,
                    contextWindow = 32_768, maxOutputTokens = 8_192,
                ),
                pricing = ModelPricing(
                    inputMicrosPerMillion = 100_000,
                    outputMicrosPerMillion = 30_000_000,
                    imageOutputMicrosPerImage = 39_000,
                ),
                evidenceDate = "2026-12-22",
            ),
            CatalogModel(
                id = "gemini-4-live",
                dialect = Dialect.GEMINI.wire,
                displayName = "Gemini 4 Live",
                capabilities = CapabilitySet(
                    vision = true, tools = true, audioIn = true, audioOut = true,
                    contextWindow = 131_072, maxOutputTokens = 8_192,
                ),
                pricing = ModelPricing(
                    inputMicrosPerMillion = 1_500_000,
                    outputMicrosPerMillion = 6_000_000,
                    audioInputMicrosPerMinute = 60_000,
                    audioOutputMicrosPerMinute = 240_000,
                ),
                voiceLanguages = listOf("en", "ar"),
                evidenceDate = GEMINI_EVIDENCE_DATE,
            ),
            CatalogModel(
                id = "gemini-3.8-live",
                dialect = Dialect.GEMINI.wire,
                displayName = "Gemini 3.8 Live",
                capabilities = CapabilitySet(
                    vision = true, tools = true, audioIn = true, audioOut = true,
                    contextWindow = 131_072, maxOutputTokens = 8_192,
                ),
                pricing = ModelPricing(
                    inputMicrosPerMillion = 750_000,
                    outputMicrosPerMillion = 3_000_000,
                    audioInputMicrosPerMinute = 45_000,
                    audioOutputMicrosPerMinute = 180_000,
                ),
                voiceLanguages = listOf("en", "ar"),
                evidenceDate = GEMINI_EVIDENCE_DATE,
            ),
            CatalogModel(
                id = "deepseek-v4.1-flash",
                dialect = Dialect.OPENAI_CHAT_COMPAT.wire,
                displayName = "DeepSeek V4.1 Flash",
                capabilities = CapabilitySet(
                    vision = true, tools = true, jsonSchema = true, promptCaching = true, reasoning = true,
                    contextWindow = 1_000_000, maxOutputTokens = 65_536,
                ),
                pricing = ModelPricing(
                    inputMicrosPerMillion = 150_000,
                    cachedInputMicrosPerMillion = 3_000,
                    outputMicrosPerMillion = 600_000,
                ),
                evidenceDate = GEMINI_EVIDENCE_DATE,
            ),
            CatalogModel(
                id = "deepseek-v4.1-flash-fast",
                dialect = Dialect.OPENAI_CHAT_COMPAT.wire,
                displayName = "DeepSeek V4.1 Flash Fast",
                capabilities = CapabilitySet(
                    vision = true, tools = true, jsonSchema = true, promptCaching = true, reasoning = true,
                    contextWindow = 1_000_000, maxOutputTokens = 65_536,
                ),
                pricing = ModelPricing(
                    inputMicrosPerMillion = 300_000,
                    cachedInputMicrosPerMillion = 6_000,
                    outputMicrosPerMillion = 1_200_000,
                ),
                evidenceDate = GEMINI_EVIDENCE_DATE,
            ),
            CatalogModel(
                id = "deepseek-v4-pro",
                dialect = Dialect.OPENAI_CHAT_COMPAT.wire,
                displayName = "DeepSeek V4 Pro",
                capabilities = CapabilitySet(
                    vision = true, tools = true, jsonSchema = true, promptCaching = true, reasoning = true,
                    contextWindow = 1_000_000, maxOutputTokens = 65_536,
                ),
                pricing = ModelPricing(
                    inputMicrosPerMillion = 500_000,
                    cachedInputMicrosPerMillion = 10_000,
                    outputMicrosPerMillion = 2_000_000,
                ),
                evidenceDate = GEMINI_EVIDENCE_DATE,
            ),
            CatalogModel(
                id = "hy4-flash",
                dialect = Dialect.OPENAI_CHAT_COMPAT.wire,
                displayName = "HY4 Flash",
                capabilities = CapabilitySet(
                    tools = true, jsonSchema = true, promptCaching = true, reasoning = true,
                    contextWindow = 1_048_576, maxOutputTokens = 65_536,
                ),
                pricing = ModelPricing(
                    inputMicrosPerMillion = 70_000,
                    cachedInputMicrosPerMillion = 3_000,
                    outputMicrosPerMillion = 281_000,
                ),
                evidenceDate = GEMINI_EVIDENCE_DATE,
            ),
            CatalogModel(
                id = "text-embedding-3-small",
                dialect = Dialect.OPENAI_CHAT_COMPAT.wire,
                displayName = "Text Embedding 3 Small",
                capabilities = CapabilitySet(embeddings = true, contextWindow = 8_192, maxOutputTokens = 0),
                pricing = ModelPricing(inputMicrosPerMillion = 20_000, outputMicrosPerMillion = 0),
                evidenceDate = GEMINI_EVIDENCE_DATE,
            ),
            CatalogModel(
                id = "gemini-embedding-001",
                dialect = Dialect.GEMINI.wire,
                displayName = "Gemini Embedding 001",
                capabilities = CapabilitySet(embeddings = true, contextWindow = 2_048, maxOutputTokens = 0),
                pricing = ModelPricing(inputMicrosPerMillion = 150_000, outputMicrosPerMillion = 0),
                evidenceDate = EVIDENCE_DATE,
            ),
            // Dedicated single-pass Decision models (Google Decisions API & OpenCode Go System One API).
            CatalogModel(
                id = "gemini-decision-2",
                dialect = Dialect.GEMINI.wire,
                displayName = "Gemini Decision 2",
                capabilities = CapabilitySet(
                    vision = true, pdf = true, audioIn = true, decision = true,
                    contextWindow = 262_144, maxOutputTokens = 0,
                ),
                pricing = ModelPricing(inputMicrosPerMillion = 100_000, outputMicrosPerMillion = 0),
                evidenceDate = "2026-12-19",
            ),
            CatalogModel(
                id = "gemini-decision-1",
                dialect = Dialect.GEMINI.wire,
                displayName = "Gemini Decision 1",
                capabilities = CapabilitySet(
                    vision = true, pdf = true, audioIn = true, decision = true,
                    contextWindow = 262_144, maxOutputTokens = 0,
                ),
                pricing = ModelPricing(inputMicrosPerMillion = 100_000, outputMicrosPerMillion = 0),
                evidenceDate = "2026-12-19",
            ),
            CatalogModel(
                id = "gemini-decision-2",
                dialect = Dialect.OPENAI_CHAT_COMPAT.wire,
                displayName = "Gemini Decision 2",
                capabilities = CapabilitySet(
                    vision = true, pdf = true, audioIn = true, decision = true,
                    contextWindow = 262_144, maxOutputTokens = 0,
                ),
                pricing = ModelPricing(inputMicrosPerMillion = 100_000, outputMicrosPerMillion = 0),
                evidenceDate = "2026-12-19",
            ),
            CatalogModel(
                id = "gemini-decision-1",
                dialect = Dialect.OPENAI_CHAT_COMPAT.wire,
                displayName = "Gemini Decision 1",
                capabilities = CapabilitySet(
                    vision = true, pdf = true, audioIn = true, decision = true,
                    contextWindow = 262_144, maxOutputTokens = 0,
                ),
                pricing = ModelPricing(inputMicrosPerMillion = 100_000, outputMicrosPerMillion = 0),
                evidenceDate = "2026-12-19",
            ),
            CatalogModel(
                id = "jev-1.16",
                dialect = Dialect.OPENAI_CHAT_COMPAT.wire,
                displayName = "Jev 1.16",
                capabilities = CapabilitySet(
                    vision = true, decision = true,
                    contextWindow = 64_000, maxOutputTokens = 0,
                ),
                pricing = ModelPricing(inputMicrosPerMillion = 21_000, outputMicrosPerMillion = 0),
                evidenceDate = "2026-12-19",
            ),
            CatalogModel(
                id = "jev-1.14",
                dialect = Dialect.OPENAI_CHAT_COMPAT.wire,
                displayName = "Jev 1.14",
                capabilities = CapabilitySet(
                    vision = true, decision = true,
                    contextWindow = 64_000, maxOutputTokens = 0,
                ),
                pricing = ModelPricing(inputMicrosPerMillion = 42_000, outputMicrosPerMillion = 0),
                evidenceDate = "2026-12-19",
            ),
            CatalogModel(
                id = "gpt-6-luna-decision",
                dialect = Dialect.OPENAI_CHAT_COMPAT.wire,
                displayName = "GPT-6 Luna Decision",
                capabilities = CapabilitySet(
                    vision = true, decision = true,
                    contextWindow = 1_050_000, maxOutputTokens = 0,
                ),
                pricing = ModelPricing(inputMicrosPerMillion = 100_000, outputMicrosPerMillion = 0),
                evidenceDate = "2026-12-19",
            ),
        ),
    )
}
