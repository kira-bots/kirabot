# Kira Bot R1 — Known Limitations & Platform Notes (T-R1-REL-01)

1. **No Cloud Sync in R1:** Data is local-first on each device. Cross-device migration uses encrypted `kira-backup-v1` archives (Argon2id + XChaCha20-Poly1305). Automatic multi-device sync is planned for R2.
2. **Apple `NSURLSession` DNS Pinning:** On Android and desktop JVM, `SsrfGuard` pins resolved public IPs inside OkHttp's `Dns` callback. On Apple platforms, `NSURLSession` does not expose custom DNS pinning; `SsrfGuard` still checks resolution before connecting (documented residual risk).
3. **Background Polling on Mobile:** iOS `BGAppRefreshTask` and Android `WorkManager` run opportunistically under OS battery policies. Real-time T3 monitoring (`<= 10 s`) is guaranteed on desktop while running; mobile notifications are best-effort.
4. **Desktop-Only Local Stdio MCP:** Spawning local stdio MCP subprocesses is compiled only into desktop builds; mobile supports Streamable HTTP MCP servers only.
5. **No Consumer Subscription OAuth for Anthropic/OpenAI/Gemini:** Per provider terms (`docs/dev/provider-policy.md`), R1 uses API keys, OpenRouter PKCE, or local OpenAI-compatible servers (Ollama / `llama.cpp`).
6. **Hardware Qualification Pending Physical Devices:** Automated CI covers unit, contract, desktop, Android emulator, and iOS simulator verification. Physical hardware items (real Bluetooth/speakerphone AEC, killed-app OEM alarm delivery, physical biometric hardware, TestFlight/Play closed track) require execution on owner hardware (`docs/qualification/r1-device-matrix.md`).
