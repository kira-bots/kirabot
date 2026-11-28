# Model catalog format and signing (T-R1-PROV-01)

Owner: Gemini 4 Neon. Date: 2026-11-28 (Africa/Cairo). Status: implemented in `domain/providers`.

The signed model catalog (`catalog.json`) supplies model capabilities, context windows, integer micro-dollar pricing, voice languages and deprecation dates without requiring any dynamic backend service (ADR-006, architecture §7.3).

## Schema v1

```json
{
  "schemaVersion": 1,
  "version": "2026.11.28-r1",
  "generatedAtEpochMillis": 1795824000000,
  "priceEvidenceDate": "2026-11-28",
  "models": [
    {
      "id": "gpt-4.1",
      "dialect": "openai_responses",
      "displayName": "GPT-4.1",
      "capabilities": {
        "vision": true,
        "pdf": true,
        "tools": true,
        "audioIn": false,
        "audioOut": false,
        "jsonSchema": true,
        "webSearch": true,
        "promptCaching": true,
        "embeddings": false,
        "reasoning": false,
        "contextWindow": 1047576,
        "maxOutputTokens": 32768
      },
      "pricing": {
        "inputMicrosPerMillion": 2000000,
        "cachedInputMicrosPerMillion": 500000,
        "cacheWriteMicrosPerMillion": 0,
        "outputMicrosPerMillion": 8000000,
        "audioInputMicrosPerMinute": 0,
        "audioOutputMicrosPerMinute": 0,
        "currency": "USD"
      },
      "voiceLanguages": [],
      "deprecatedAt": null,
      "evidenceDate": "2026-11-28"
    }
  ]
}
```

### Rules

- **Prices** are integer micro-dollars (1 USD = `1_000_000`) per 1,000,000 tokens or per audio minute.
- **Evidence dates** (`priceEvidenceDate` and per-model `evidenceDate`) record the date the provider pricing page was last checked.
- **Staleness:** if `now - generatedAtEpochMillis > 45 days`, `CatalogState.isPriceStale` is `true` and cost displays show an "estimate" notice.
- **Unknown models:** routes referencing models absent from the catalog (such as local `llama.cpp`/Ollama models or new OpenRouter IDs) fall back to default capabilities merged with per-route `CapabilityOverrides`.

## Signing and verification

- The catalog JSON bytes are signed with an Ed25519 private key in the `catalog` GitHub Actions environment (T-R1-CI-04).
- The detached 64-byte signature is published alongside `catalog.json` as `catalog.json.sig` (either raw 64 bytes or 128 hex characters).
- Kira pins the 32-byte Ed25519 public key as a build constant in `CatalogService`.
- On refresh:
  1. `CatalogService.refresh` fetches `catalog.json` and `catalog.json.sig` through `EgressBroker.client(EgressPurpose.KIRA_DOMAIN, origin)`.
  2. `Ed25519.verify(signature, payloadBytes, pinnedPublicKey)` must succeed before JSON parsing is accepted.
  3. `schemaVersion` must equal `1` and `models` must be non-empty.
  4. On any network, signature, or parse failure, the previous valid catalog (starting with `BundledCatalog.default`) remains active untouched.
