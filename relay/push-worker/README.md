# Kira Zero-Knowledge Stateless Push Relay

A stateless Cloudflare Worker that forwards opaque End-to-End Encrypted (`kira-push-v1`) push envelopes to **Apple APNs (HTTP/2)** and **Firebase Cloud Messaging (HTTP v1)** without storing any database, user identifiers, device tokens, or notification plaintext.

## Zero-Knowledge Architecture

- **Zero storage:** No KV, D1, R2, or Durable Objects.
- **`POST /v1/register`:** Accepts `{ platform, token, sandbox, app_id, ttl_seconds? }`, seals `{ v: 1, platform, token, sandbox, app_id, exp }` in RAM with AES-256-GCM (`RELAY_HANDLE_KEY_B64`, AAD `kira-push-handle-v1`), and returns an opaque `push_handle`. Nothing is persisted on the relay.
- **`POST /v1/push`:** Accepts `{ push_handle, envelope_b64, ttl_seconds?, collapse_id? }`, unseals `push_handle` in RAM, enforces an in-memory per-handle-hash rate limit, forwards ONLY the opaque `envelope_b64` to APNs (`mutable-content: 1`, ES256 JWT) or FCM (`priority: "HIGH"`, data-only, RS256 OAuth2), and immediately discards the unsealed token.
- **`GET /health`:** Returns `{ ok: true, stateless: true }`.

## Deployment

```bash
wrangler secret put RELAY_HANDLE_KEY_B64     # openssl rand -base64 32
wrangler secret put APNS_KEY_P8              # contents of AuthKey_XXXXXXXXXX.p8
wrangler secret put APNS_KEY_ID              # XXXXXXXXXX
wrangler secret put APNS_TEAM_ID             # Your 10-char Apple Team ID
wrangler secret put FCM_SERVICE_ACCOUNT_JSON # Google service account JSON
wrangler deploy
```

## Running Unit Tests

Uses pure standard Web Crypto (`crypto.subtle`) and Node's built-in test runner (Node 22.6+ / Node 24+):

```bash
npm test
```
