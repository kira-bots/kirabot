# Kira Bot — Privacy Policy & Store Data Safety (T-R1-REL-01)

## Core Principle: Local-First, Bring Your Own Keys
- Kira stores conversations, memories, notes, reminders, and attachments **encrypted on your device** (`SQLCipher` / `SQLite3MultipleCiphers` + `XChaCha20-Poly1305` blobs).
- Kira does **not** run a mandatory cloud backend or collect user analytics or telemetry.
- Network traffic goes **only** to destinations you explicitly configure (AI provider accounts, MCP servers, T3 Code machines) or public URLs when `url_read` is enabled, enforced by `EgressBroker` and inspectable in **Settings → Where did my data go?** (`egress_log`).

## Data Shared With Third Parties
- **AI Providers (OpenAI, Anthropic, Google Gemini, OpenRouter, or custom/local servers):** Only the prompts, selected retrieved memories, and attachments you choose to send to your configured route. API keys are kept in the OS keystore (`Android Keystore`, `iOS/macOS Keychain`, desktop secret service) and sent only in HTTP headers.
- **MCP Servers & T3 Code Machines:** Only when explicitly configured and permitted by per-tool policies (`allow`/`ask`/`deny`) and approval cards.
- **Diagnostics Bundles:** Opt-in manual export only; stripped of secrets, emails, URLs with query parameters, and tokens via `LogRedactor` before writing.

## Permissions & Declarations
- **Microphone:** Used only while recording a voice message or during an active live voice session (with a visible live indicator).
- **Notifications & Exact Alarms:** Used only for user-created reminders and watched T3 milestones; lock-screen previews are redacted by default.
- **Calendar (Read-Only):** Optional, requested in context to populate the Today card and `calendar_read`.
- **Biometrics:** Optional app lock (`AppLockController`).
