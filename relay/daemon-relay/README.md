# Kira Link — Zero-Knowledge Daemon Relay (`relay/daemon-relay`)

Lightweight Cloudflare Worker + Hibernatable Durable Object implementing the `kira-link-v1` rendezvous protocol for `kira-daemon` hosts behind NAT, Oblien dark microVMs, Docker containers, or home routers.

## Security Properties
- **Zero-Knowledge Payloads:** All RPC requests, files, terminal outputs, browser snapshots, and pairing claims are end-to-end encrypted (`X25519` ephemeral ECDH + `XChaCha20-Poly1305`) between the client and daemon before touching the relay.
- **Ed25519 Anti-Hijack Registration:** Daemons prove ownership of `node_id` (`node_<sha256(host_pubkey)[0..16]>`) by signing a fresh 32-byte server challenge with their permanent `Ed25519` private key.
- **Zero Idle CPU Cost:** Uses Cloudflare Durable Object WebSocket Hibernation (`ctx.acceptWebSocket`), so idle connected daemons consume zero CPU billing.
- **Zero Lock-In:** Self-host on Cloudflare (`wrangler deploy`) or run the identical built-in Rust relay via `kira-daemon relay --bind 0.0.0.0:8443`.

## Endpoints
- `GET /health` — health probe (`{"status":"ok","protocol":"kira-link-v1"}`)
- `GET /v1/status/:nodeId` — checks whether a verified daemon is currently bound (`{"nodeId":"...","online":true}`)
- `GET /v1/node/:nodeId` — outbound WebSocket from `kira-daemon` (Ed25519 challenge-response bind)
- `POST /v1/relay/:nodeId` — forwards one opaque E2EE `kira-link-v1` envelope to the bound daemon and returns the opaque E2EE response
