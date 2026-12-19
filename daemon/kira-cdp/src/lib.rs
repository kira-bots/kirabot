//! `kira-cdp`: Pure-Rust Tier 2 Authenticated Server Browser engine for Kira Bot.
//!
//! Architecture:
//! - [`ssrf_proxy`]: In-process HTTP/`CONNECT` proxy with single-resolution DNS pinning and
//!   exact Kira `SsrfGuard` + `AddressClassifier` rules.
//! - [`profile_vault`]: Per-`(space_id, profile_id)` isolated encrypted browser profiles
//!   (`gocryptfs` on bare Linux VPS + pure-Rust `XChaCha20-Poly1305` encrypted `tar` into `tmpfs`
//!   fallback, HKDF key derivation, instant crypto-shred).
//! - [`launcher`]: Lazy Chrome + Xvfb launcher over `--remote-debugging-pipe` (`fd 3`/`fd 4`,
//!   zero `:9222` TCP port) with idle hibernation (0 MB RAM at rest).
//! - [`cdp`]: Thin async CDP client over `\0`-framed pipes (+ optional plain WS transport for tests)
//!   with `Fetch.enable` scheme guard and download/file-chooser lockdown.
//! - [`snapshot`]: Viewport-pruned AXTree + DOMSnapshot compiler (`@e1..@e100`) with secret
//!   redaction, 140-char label truncation, and stale `snapshot_id` rejection.
//! - [`hitl_guard`]: Deterministic EN + AR pre-click HITL classifier + red-box JPEG annotator.
//! - [`screencast`]: Ack-paced `Page.startScreencast` with drop-oldest flow control, 0 KB/s idle
//!   bandwidth, total LLM blindness during human takeover, and WebAuthn/Passkey hint detection.
//! - [`session`]: High-level `BrowserService` handling all `browser.*` JSON-RPC methods.

pub mod cdp;
pub mod hitl_guard;
pub mod launcher;
pub mod profile_vault;
pub mod screencast;
pub mod session;
pub mod snapshot;
pub mod ssrf_proxy;
