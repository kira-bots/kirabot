# Kira Unified Local Simulator (`kira-sim-backend`)

`testing/sim/kira-sim-backend.py` is a zero-dependency Python HTTP + WebSocket server that simulates every external protocol Kira speaks so you can run, explore, and verify the entire app locally or in CI with zero real API keys or cloud services.

## Quick Start

```bash
python3 testing/sim/kira-sim-backend.py --port 8787
```

Verify every simulated protocol locally:

```bash
python3 testing/sim/test_sim_backend.py
```

## Simulated Endpoints

| Endpoint | Protocol | Features Exercised |
| --- | --- | --- |
| `GET /v1/models` | OpenAI-compatible | Model picker discovery, `kira-sim-main`, `kira-sim-fast`, `kira-sim-failover`, `text-embedding-sim` filtering, invalid API key (`401`) |
| `POST /v1/chat/completions` | OpenAI-compatible SSE | Streaming, reasoning, tool calls, HITL approvals, failover (`500`/`429`), stop/drop/outage recovery, Markdown tables/code, Arabic RTL, structured planner/memory JSON |
| `POST /v1/embeddings` | OpenAI-compatible | Deterministic semantic vectors for Memory & Space PDF RAG hybrid search |
| `POST /v1/audio/transcriptions` | OpenAI Audio | WAV voice message transcription |
| `POST /v1/realtime/client_secrets` + `WS /v1/realtime` | OpenAI GA Realtime | Ephemeral `ek_*` minting, Live Voice captions, PCM16 output, barge-in cancel |
| `POST /mcp/tools` | Streamable HTTP MCP `2025-11-25` | `initialize`, `notifications/initialized`, paginated `tools/list`, `tools/call`, server fault quarantine |
| `/.well-known/*`, `/oauth/*`, `POST /mcp`, `WS /ws` | T3 Code Bridge | RFC 9728/8414/7591 OAuth 2.1 PKCE pairing, T3 MCP tools, `T3-Mode-Limit`, SEP-3415 `events/poll`, Effect-RPC diffs & runtime approvals |
| `POST\|PUT /webhook/*` | Outbound Webhook Sink | Approved `webhook_call` execution & Network Egress activity log |
| `GET /sim/status`, `POST /sim/reset`, `POST /sim/fault` | Simulator Control | Live state inspection, reset between tests, dynamic fault injection |
