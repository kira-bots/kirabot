//! Ack-paced `Page.startScreencast` controller with drop-oldest flow control,
//! zero idle bandwidth, total LLM blindness during human takeover, and WebAuthn/Passkey detection.

use std::collections::VecDeque;
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

use serde::{Deserialize, Serialize};
use thiserror::Error;

use crate::cdp::{CdpClient, CdpError};
use crate::hitl_guard::normalize_for_match;

pub const MIN_QUALITY: u8 = 45;
pub const MAX_QUALITY: u8 = 65;
pub const DEFAULT_QUALITY: u8 = 55;

pub const MIN_MAX_WIDTH: u32 = 540;
pub const MAX_MAX_WIDTH: u32 = 720;
pub const DEFAULT_MAX_WIDTH: u32 = 640;

const HIGH_FRAME_BYTES: usize = 64 * 1024;
const LOW_FRAME_BYTES: usize = 24 * 1024;
const HIGH_ACK_RTT_MS: u64 = 220;
const LOW_ACK_RTT_MS: u64 = 80;

#[derive(Debug, Error, PartialEq, Eq)]
pub enum ScreencastError {
    #[error("human takeover is active; LLM access is paused and completely blind until handed back")]
    LlmBlindDuringTakeover,
    #[error("screencast is idle (0 KB/s) — attach a live takeover client first")]
    NotStreaming,
}

/// Adaptive screencast encoding parameters strictly bounded to `quality: 45..=65` and `max_width: 540..=720`.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ScreencastConfig {
    pub quality: u8,
    pub max_width: u32,
    pub max_height: u32,
    pub every_nth_frame: u32,
    pub max_buffered_frames: usize,
}

impl Default for ScreencastConfig {
    fn default() -> Self {
        Self {
            quality: DEFAULT_QUALITY,
            max_width: DEFAULT_MAX_WIDTH,
            max_height: 1280,
            every_nth_frame: 1,
            max_buffered_frames: 1,
        }
    }
}

impl ScreencastConfig {
    pub fn clamped(self) -> Self {
        Self {
            quality: self.quality.clamp(MIN_QUALITY, MAX_QUALITY),
            max_width: self.max_width.clamp(MIN_MAX_WIDTH, MAX_MAX_WIDTH),
            max_height: self.max_height.clamp(480, 1600),
            every_nth_frame: self.every_nth_frame.max(1),
            max_buffered_frames: self.max_buffered_frames.max(1),
        }
    }
}

/// Single JPEG screencast frame delivered from Chrome to the human mobile takeover canvas.
#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ScreencastFrame {
    pub cdp_frame_session_id: i64,
    pub jpeg_base64: String,
    pub device_width: u32,
    pub device_height: u32,
    pub page_scale_factor: f64,
    pub received_epoch_ms: u64,
    pub encoded_bytes: usize,
}

/// Advisory hint emitted when a WebAuthn / Passkey prompt is detected on the server browser.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PasskeyHint {
    pub detected: bool,
    pub reason: String,
    pub ble_proximity_notice: bool,
    pub suggest_tier1_phone: bool,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct ScreencastStats {
    pub streaming: bool,
    pub takeover_active: bool,
    pub quality: u8,
    pub max_width: u32,
    pub dropped_frames: u64,
    pub delivered_frames: u64,
    pub buffered_frames: usize,
    pub bytes_per_sec_estimate: u64,
}

struct ScreencastInner {
    config: ScreencastConfig,
    streaming: bool,
    queue: VecDeque<ScreencastFrame>,
    last_frame_sent_at: Option<Instant>,
    last_acked_session_id: Option<i64>,
    pending_ack_session_id: Option<i64>,
    recent_bytes: u64,
    window_start: Instant,
}

/// Manages ack-paced screencasting, drop-oldest queuing, adaptive JPEG quality, and total LLM blindness.
pub struct ScreencastController {
    takeover_active: AtomicBool,
    dropped_frames: AtomicU64,
    delivered_frames: AtomicU64,
    inner: Mutex<ScreencastInner>,
}

impl Default for ScreencastController {
    fn default() -> Self {
        Self::new(ScreencastConfig::default())
    }
}

impl ScreencastController {
    pub fn new(config: ScreencastConfig) -> Self {
        Self {
            takeover_active: AtomicBool::new(false),
            dropped_frames: AtomicU64::new(0),
            delivered_frames: AtomicU64::new(0),
            inner: Mutex::new(ScreencastInner {
                config: config.clamped(),
                streaming: false,
                queue: VecDeque::with_capacity(2),
                last_frame_sent_at: None,
                last_acked_session_id: None,
                pending_ack_session_id: None,
                recent_bytes: 0,
                window_start: Instant::now(),
            }),
        }
    }

    /// Enforces total LLM blindness whenever the user has taken over interactive control.
    pub fn assert_llm_permitted(&self) -> Result<(), ScreencastError> {
        if self.takeover_active.load(Ordering::SeqCst) {
            return Err(ScreencastError::LlmBlindDuringTakeover);
        }
        Ok(())
    }

    pub fn is_takeover_active(&self) -> bool {
        self.takeover_active.load(Ordering::SeqCst)
    }

    /// Enters human takeover mode (blinds the LLM immediately) and marks screencast active.
    pub fn begin_takeover(&self, config_override: Option<ScreencastConfig>) -> ScreencastConfig {
        self.takeover_active.store(true, Ordering::SeqCst);
        let mut inner = self.inner.lock().expect("screencast mutex poisoned");
        if let Some(cfg) = config_override {
            inner.config = cfg.clamped();
        }
        inner.streaming = true;
        inner.queue.clear();
        inner.recent_bytes = 0;
        inner.window_start = Instant::now();
        inner.config
    }

    /// Ends human takeover mode, clears any buffered human-session frames so they can never leak,
    /// and stops streaming (returning bandwidth to 0 KB/s).
    pub fn end_takeover(&self) {
        {
            let mut inner = self.inner.lock().expect("screencast mutex poisoned");
            inner.streaming = false;
            inner.queue.clear();
            inner.pending_ack_session_id = None;
            inner.recent_bytes = 0;
        }
        self.takeover_active.store(false, Ordering::SeqCst);
    }

    /// Starts `Page.startScreencast` over CDP and begins human takeover (LLM blinded).
    /// Rolls back takeover state if `Page.startScreencast` fails so the LLM is never permanently blinded.
    pub async fn start_cdp_screencast(
        &self,
        cdp: &Arc<CdpClient>,
        cdp_session_id: Option<&str>,
        config_override: Option<ScreencastConfig>,
    ) -> Result<ScreencastConfig, CdpError> {
        let cfg = self.begin_takeover(config_override);
        if let Err(err) = cdp
            .page_start_screencast(
                "jpeg",
                cfg.quality,
                cfg.max_width,
                cfg.max_height,
                cfg.every_nth_frame,
                cdp_session_id,
            )
            .await
        {
            self.end_takeover();
            return Err(err);
        }
        Ok(cfg)
    }

    /// Stops `Page.stopScreencast` over CDP and returns control back to the LLM (0 KB/s idle).
    pub async fn stop_cdp_screencast(
        &self,
        cdp: &Arc<CdpClient>,
        cdp_session_id: Option<&str>,
    ) -> Result<(), CdpError> {
        let res = cdp.page_stop_screencast(cdp_session_id).await;
        self.end_takeover();
        res.map(|_| ())
    }

    /// Ingests an incoming CDP `Page.screencastFrame` using drop-oldest flow control.
    ///
    /// Returns `Some(dropped_session_id)` if an older unconsumed frame was dropped so the caller
    /// can immediately ack it to Chrome without stalling the compositor pipeline.
    /// When idle (`streaming == false`), drops the frame immediately and transfers 0 KB/s.
    pub fn push_frame(&self, frame: ScreencastFrame) -> Option<i64> {
        let mut inner = self.inner.lock().expect("screencast mutex poisoned");
        if !inner.streaming {
            return Some(frame.cdp_frame_session_id);
        }

        let dropped_sid = if inner.queue.len() >= inner.config.max_buffered_frames {
            let old = inner.queue.pop_front();
            if old.is_some() {
                self.dropped_frames.fetch_add(1, Ordering::SeqCst);
            }
            old.map(|f| f.cdp_frame_session_id)
        } else {
            None
        };

        // Adapt quality down slightly if individual frames grow too large
        if frame.encoded_bytes > HIGH_FRAME_BYTES && inner.config.quality > MIN_QUALITY {
            inner.config.quality = (inner.config.quality - 3).max(MIN_QUALITY);
        }

        inner.recent_bytes = inner.recent_bytes.saturating_add(frame.encoded_bytes as u64);
        inner.queue.push_back(frame);
        dropped_sid
    }

    /// Pops the newest available frame for the mobile canvas and records its send timestamp
    /// for RTT-based quality adaptation.
    pub fn take_next_frame(&self) -> Result<Option<ScreencastFrame>, ScreencastError> {
        let mut inner = self.inner.lock().expect("screencast mutex poisoned");
        if !inner.streaming {
            return Err(ScreencastError::NotStreaming);
        }
        let frame = inner.queue.pop_front();
        if let Some(ref f) = frame {
            inner.pending_ack_session_id = Some(f.cdp_frame_session_id);
            inner.last_frame_sent_at = Some(Instant::now());
            self.delivered_frames.fetch_add(1, Ordering::SeqCst);
        }
        Ok(frame)
    }

    /// Records a mobile client frame acknowledgement, adapting JPEG quality within `45..=65`
    /// based on measured round-trip pacing.
    pub fn record_client_ack(&self, frame_session_id: i64, last_frame_bytes: usize) -> ScreencastConfig {
        let mut inner = self.inner.lock().expect("screencast mutex poisoned");
        inner.last_acked_session_id = Some(frame_session_id);
        if inner.pending_ack_session_id == Some(frame_session_id) {
            inner.pending_ack_session_id = None;
        }
        if let Some(sent_at) = inner.last_frame_sent_at.take() {
            let rtt_ms = sent_at.elapsed().as_millis() as u64;
            if rtt_ms > HIGH_ACK_RTT_MS || last_frame_bytes > HIGH_FRAME_BYTES {
                inner.config.quality = inner.config.quality.saturating_sub(4).max(MIN_QUALITY);
                if rtt_ms > HIGH_ACK_RTT_MS * 2 {
                    inner.config.max_width = inner.config.max_width.saturating_sub(40).max(MIN_MAX_WIDTH);
                }
            } else if rtt_ms < LOW_ACK_RTT_MS && last_frame_bytes < LOW_FRAME_BYTES {
                inner.config.quality = (inner.config.quality + 2).min(MAX_QUALITY);
                inner.config.max_width = (inner.config.max_width + 20).min(MAX_MAX_WIDTH);
            }
        }
        inner.config
    }

    pub fn stats(&self) -> ScreencastStats {
        let inner = self.inner.lock().expect("screencast mutex poisoned");
        let bytes_per_sec = if !inner.streaming {
            0
        } else {
            let elapsed = inner.window_start.elapsed().max(Duration::from_millis(1));
            ((inner.recent_bytes as f64) / elapsed.as_secs_f64()).round() as u64
        };
        ScreencastStats {
            streaming: inner.streaming,
            takeover_active: self.takeover_active.load(Ordering::SeqCst),
            quality: inner.config.quality,
            max_width: inner.config.max_width,
            dropped_frames: self.dropped_frames.load(Ordering::SeqCst),
            delivered_frames: self.delivered_frames.load(Ordering::SeqCst),
            buffered_frames: inner.queue.len(),
            bytes_per_sec_estimate: bytes_per_sec,
        }
    }
}

/// Detects WebAuthn / Passkey authentication flows so the mobile UI can surface a
/// Bluetooth-proximity notice with 1-tap **"Continue on Phone (Tier 1)"** handoff.
pub fn detect_passkey_hint(
    url: &str,
    title: &str,
    visible_text: &str,
    ax_labels: &[&str],
    webauthn_api_triggered: bool,
) -> Option<PasskeyHint> {
    if webauthn_api_triggered {
        return Some(PasskeyHint {
            detected: true,
            reason: "WebAuthn credential prompt active on remote server browser".into(),
            ble_proximity_notice: true,
            suggest_tier1_phone: true,
        });
    }

    let url_lower = url.to_ascii_lowercase();
    if url_lower.contains("/webauthn") || url_lower.contains("/passkey") || url_lower.contains("fido2") {
        return Some(PasskeyHint {
            detected: true,
            reason: "Passkey / FIDO2 sign-in URL detected".into(),
            ble_proximity_notice: true,
            suggest_tier1_phone: true,
        });
    }

    let markers = [
        "sign in with a passkey",
        "use a passkey",
        "continue with passkey",
        "verify with passkey",
        "insert your security key",
        "touch your security key",
        "use touch id",
        "use face id",
        "تسجيل الدخول بمفتاح المرور",
        "استخدام مفتاح مرور",
        "مفتاح الامان",
    ];

    let combined = format!(
        "{} {} {}",
        normalize_for_match(title),
        normalize_for_match(visible_text),
        ax_labels
            .iter()
            .map(|l| normalize_for_match(l))
            .collect::<Vec<_>>()
            .join(" ")
    );

    for marker in markers {
        if combined.contains(marker) {
            return Some(PasskeyHint {
                detected: true,
                reason: format!("Passkey prompt detected ({marker})"),
                ble_proximity_notice: true,
                suggest_tier1_phone: true,
            });
        }
    }
    None
}

#[cfg(test)]
mod tests {
    use super::*;

    fn mk_frame(sid: i64, bytes: usize) -> ScreencastFrame {
        ScreencastFrame {
            cdp_frame_session_id: sid,
            jpeg_base64: "a".repeat(bytes),
            device_width: 390,
            device_height: 844,
            page_scale_factor: 1.0,
            received_epoch_ms: 1_700_000_000_000 + sid as u64,
            encoded_bytes: bytes,
        }
    }

    #[test]
    fn enforces_total_llm_blindness_and_zero_idle_bandwidth() {
        let ctrl = ScreencastController::default();
        // Idle initially: LLM permitted, 0 KB/s, frames dropped
        assert!(ctrl.assert_llm_permitted().is_ok());
        assert_eq!(ctrl.stats().bytes_per_sec_estimate, 0);
        assert_eq!(ctrl.push_frame(mk_frame(1, 10_000)), Some(1));
        assert!(matches!(ctrl.take_next_frame(), Err(ScreencastError::NotStreaming)));

        // Enter human takeover -> LLM strictly blinded!
        let cfg = ctrl.begin_takeover(Some(ScreencastConfig {
            quality: 90, // clamped down to 65
            max_width: 1920, // clamped down to 720
            ..Default::default()
        }));
        assert_eq!(cfg.quality, MAX_QUALITY);
        assert_eq!(cfg.max_width, MAX_MAX_WIDTH);
        assert_eq!(
            ctrl.assert_llm_permitted(),
            Err(ScreencastError::LlmBlindDuringTakeover)
        );

        // Push 3 frames rapidly with 1-slot buffer -> oldest frames dropped (drop-oldest flow control)
        assert_eq!(ctrl.push_frame(mk_frame(10, 20_000)), None);
        assert_eq!(ctrl.push_frame(mk_frame(11, 20_000)), Some(10));
        assert_eq!(ctrl.push_frame(mk_frame(12, 20_000)), Some(11));

        let delivered = ctrl.take_next_frame().unwrap().unwrap();
        assert_eq!(delivered.cdp_frame_session_id, 12);
        assert_eq!(ctrl.stats().dropped_frames, 2);
        assert_eq!(ctrl.stats().delivered_frames, 1);

        // Ack adapts quality cleanly within 45..=65
        let adapted = ctrl.record_client_ack(12, 100_000);
        assert!((MIN_QUALITY..=MAX_QUALITY).contains(&adapted.quality));
        assert!((MIN_MAX_WIDTH..=MAX_MAX_WIDTH).contains(&adapted.max_width));

        // End takeover -> queue purged, 0 KB/s idle, LLM permitted again
        ctrl.end_takeover();
        assert!(ctrl.assert_llm_permitted().is_ok());
        assert_eq!(ctrl.stats().bytes_per_sec_estimate, 0);
        assert_eq!(ctrl.stats().buffered_frames, 0);
    }

    #[test]
    fn detects_passkey_and_webauthn_hints_in_en_and_ar() {
        assert!(detect_passkey_hint(
            "https://github.com/sessions/webauthn",
            "Two-factor",
            "",
            &[],
            false
        )
        .is_some());

        let ar_hint = detect_passkey_hint(
            "https://accounts.example.com/login",
            "تسجيل الدخول",
            "",
            &["تسجيل الدخول بمفتاح المرور"],
            false,
        )
        .unwrap();
        assert!(ar_hint.ble_proximity_notice);
        assert!(ar_hint.suggest_tier1_phone);

        assert!(detect_passkey_hint(
            "https://news.example.com/",
            "Headlines",
            "Latest technology updates",
            &["Search"],
            false
        )
        .is_none());
    }
}
