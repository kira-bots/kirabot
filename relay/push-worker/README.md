# Kira Zero-Knowledge Stateless Push Relay

A stateless Cloudflare Worker that forwards opaque End-to-End Encrypted (`kira-push-v1`) push envelopes to **Apple APNs (HTTP/2)** and **Firebase Cloud Messaging (HTTP v1)** without storing any database, user identifiers, or device tokens.

## Zero-Knowledge Architecture & Notification Modes

- **Zero storage:** No KV, D1, R2, or Durable Objects.
- **`POST /v1/register`:** Accepts `{ platform, token, sandbox, app_id, ttl_seconds? }`, validates token/bundle ID formats (and optional `ALLOWED_APNS_TOPICS` allowlist), seals `{ v: 1, platform, token, sandbox, app_id, exp }` in RAM with AES-256-GCM (`RELAY_HANDLE_KEY_B64`, AAD `kira-push-handle-v1`), and returns an opaque `push_handle`. Nothing is persisted on the relay.
- **`POST /v1/push`:** Accepts `{ push_handle, envelope_b64, ttl_seconds?, collapse_id?, alert? }`, unseals `push_handle` in RAM, enforces `ALLOWED_APNS_TOPICS` and an in-memory per-token-hash rate limit, forwards the push to APNs (`mutable-content: 1`, ES256 JWT) or FCM (`priority: "HIGH"`, data-only, RS256 OAuth2), and immediately discards the unsealed token.
- **Zero-Knowledge Redacted Mode (Default) vs. Opt-In APNs Plaintext Preview:**
  - **Default (Zero-Knowledge Redacted Mode):** When the daemon omits `alert` (or sends only generic placeholder text), the relay forwards only the opaque E2EE `envelope_b64` plus a generic fallback alert (`"Kira"` / `"New encrypted update"`). The iOS Notification Service Extension decrypts `kira_e2ee` on-device so neither the relay nor Apple sees notification plaintext. FCM pushes are always strictly data-only (`kira_e2ee`) with no `notification` block.
  - **Opt-In Plaintext APNs Alert Preview:** If the user explicitly opts in on their daemon to send `alert: { title, body }`, the relay forwards those sanitized strings in the APNs `aps.alert` field so iOS can display a preview even if the Notification Service Extension cannot run. This mode trades zero-knowledge confidentiality for that alert preview text (it transits the relay and Apple APNs in plaintext, though nothing is stored or logged).
- **`GET /health`:** Returns `{ ok: true, stateless: true }`.

## Deployment

```bash
wrangler secret put RELAY_HANDLE_KEY_B64     # openssl rand -base64 32
wrangler secret put APNS_KEY_P8              # contents of AuthKey_XXXXXXXXXX.p8
wrangler secret put APNS_KEY_ID              # XXXXXXXXXX
wrangler secret put APNS_TEAM_ID             # Your 10-char Apple Team ID
wrangler secret put FCM_SERVICE_ACCOUNT_JSON # Google service account JSON
# Optional: restrict APNs topics (comma-separated iOS bundle IDs)
# wrangler secret put ALLOWED_APNS_TOPICS    # e.g. dev.kira.app,dev.kira.app.debug
wrangler deploy
```

## Running Unit Tests

Uses pure standard Web Crypto (`crypto.subtle`) and Node's built-in test runner (Node 22.6+ / Node 24+):

```bash
npm test
```
