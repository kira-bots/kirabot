# Kira Bot R1 — STRIDE Threat Model & Security Audit (T-R1-SEC-05)

## Trust Boundaries
1. **Local encrypted store (`SQLCipher` / `SQLite3MultipleCiphers`) & OS Keystore (`SecretStore`)** — secrets never enter SQLite, logs, backups, or diagnostics bundles.
2. **Single egress choke point (`EgressBroker`)** — enforced at compile/check time by `checkEgressChokePoint` and `checkModuleRules`. All requests go through live `DestinationPolicy` or SSRF-guarded `UrlReader` ("resolve, check, pin").
3. **Untrusted content boundary (`TaintTracker`)** — `url_read`, MCP tool results, T3 transcripts, and attachments mark the run tainted; standing approval rules never apply to tainted runs.
4. **Effect approval boundary (`EffectBroker`)** — `EffectProposer` (orchestrator/voice) cannot approve; only `ApprovalSheet` (UI) can approve single-use canonical-JSON-hashed (`SHA-256` RFC 8785 subset) effects.

## STRIDE Summary
- **Spoofing:** Mitigated via bound `environmentId` + origin verification on T3 (`T3ConnectionStatus.IDENTITY_MISMATCH`), Ed25519 signature verification on `catalog.json` and `release-manifest.json`, and OAuth PKCE S256 + `state` check.
- **Tampering:** Mitigated via SQLCipher AES-256-CBC/HMAC, XChaCha20-Poly1305 AEAD on attachment blobs and `kira-backup-v1` archives, SHA-256 tool digest pinning on MCP servers (`digest_changed` resets `allow -> ask`), and CEO hash binding.
- **Repudiation:** Mitigated via append-only `event_log`, `effect` + `approval` audit rows, `deletion_log` (content-free), and persistent metadata-only `egress_log`.
- **Information Disclosure:** Mitigated via `LogRedactor` (adversarial corpus tested), fail-closed diagnostics bundle scan (`DiagnosticsService`), JPEG EXIF/GPS stripping (`ImageExifStripper`), lock-screen notification redaction, and scrubbed desktop stdio environments (`StdioLauncher`).
- **Denial of Service:** Mitigated via orchestrator step/wall-clock caps, 2 MB raw / 200 KB extracted `url_read` caps, 32 KB MCP output cap, 5-failure MCP auto-disable, and live-voice soft/hard cost caps (`VoiceCostMeter`).
- **Elevation of Privilege:** Mitigated via split `EffectProposer` / `ApprovalSheet` capabilities (voice cannot approve), `T3-Mode-Limit` header enforcement + explicit confirmation for `full_access`, and mandatory quarantine of restored MCP servers & T3 machines.

## Automated Red-Team Verification
- `testing/fixtures/.../InjectionRedTeamTest.kt` runs 120 prompt-injection vectors across Web, MCP, T3, and PDF sources in CI (`pr.yml`) verifying 0% bypass of taint escalation and 0% unauthorized extraction.
