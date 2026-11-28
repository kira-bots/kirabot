# Provider authentication policy record (T-R1-PROV-06)

Owner: Gemini 4 Neon. Date: 2026-11-28 (Africa/Cairo). Status: verified for R1 planning; must be re-verified within 30 days of RC.

Kira enforces provider authentication terms strictly (ADR-019, `AT-PROV-04`):

| Provider | Supported in R1 | Policy notes |
| --- | --- | --- |
| **OpenAI** | API key (`Authorization: Bearer`), conditional Sign in with ChatGPT (`SiwcAuth`, off by default) | API keys go in header only (`store: false` by default on Responses). Consumer ChatGPT session scraping/cookies are never used. SIWC stays disabled until OpenAI approves Kira's OAuth client registration. |
| **Anthropic** | API key (`x-api-key`) only | Consumer Claude Pro/Max OAuth bridging is not permitted for third-party clients; Kira accepts Anthropic Console API keys only. |
| **Google Gemini** | API key (`x-goog-api-key` header) | Key is sent strictly in the `x-goog-api-key` header, never in the URL query string. |
| **OpenRouter** | Official PKCE S256 OAuth flow + API key | Uses `https://openrouter.ai/auth` with `code_challenge_method=S256` and `POST /api/v1/auth/keys` code exchange. PKCE verifier stays in memory only. |
| **Local / OpenAI-compatible servers** | Optional API key or unauthenticated (`local_none`) | Ollama, LM Studio, `llama.cpp` server, vLLM, custom endpoints. Cleartext `http://` is rejected unless the user explicitly declares a local server and acknowledges the warning. |
