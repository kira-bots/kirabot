use crate::crypto::verify_ed25519_hex;
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use std::path::{Path, PathBuf};
use std::time::Duration;
use thiserror::Error;
use tokio::process::Command;

#[derive(Debug, Error)]
pub enum OtaError {
    #[error("OTA release public key not configured")]
    ReleaseKeyMissing,
    #[error("OTA signature verification failed: {0}")]
    InvalidSignature(String),
    #[error("SHA-256 mismatch: expected {expected}, actual {actual}")]
    ChecksumMismatch { expected: String, actual: String },
    #[error("artifact '{0}' not found in SHA256SUMS")]
    ArtifactNotInManifest(String),
    #[error("HTTP download error: {0}")]
    Download(String),
    #[error("staged binary --self-check failed: {0}")]
    SelfCheckFailed(String),
    #[error("filesystem error during OTA swap: {0}")]
    Io(#[from] std::io::Error),
    #[error("post-swap health check failed; rolled back to previous binary: {0}")]
    RolledBack(String),
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct OtaUpdateRequest {
    pub target_version: String,
    pub artifact_url: String,
    pub expected_sha256: String,
    pub release_signature_hex: String,
    /// Optional explicit URL to `SHA256SUMS`; if omitted, derived from `artifact_url`'s directory.
    #[serde(default)]
    pub sha256sums_url: Option<String>,
    /// Optional explicit inline `SHA256SUMS` manifest text (verified with `release_signature_hex`).
    #[serde(default)]
    pub sha256sums_text: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct OtaSwapReport {
    pub target_version: String,
    pub binary_path: PathBuf,
    pub backup_path: PathBuf,
    pub sha256: String,
}

/// Verifies the detached Ed25519 signature (`SHA256SUMS.sig` hex) over `sha256sums_bytes`.
pub fn verify_sha256sums_signature(
    release_pubkey_hex: &str,
    sha256sums_bytes: &[u8],
    signature_hex: &str,
) -> Result<(), OtaError> {
    verify_ed25519_hex(release_pubkey_hex, sha256sums_bytes, signature_hex)
        .map_err(|e| OtaError::InvalidSignature(e.to_string()))
}

/// Parses standard `sha256sum` format (`<64-hex>  <filename>`) and extracts the digest for `artifact_name`.
pub fn lookup_checksum_in_manifest(
    manifest_text: &str,
    artifact_name: &str,
) -> Result<String, OtaError> {
    for line in manifest_text.lines() {
        let trimmed = line.trim();
        if trimmed.is_empty() || trimmed.starts_with('#') {
            continue;
        }
        let mut parts = trimmed.split_whitespace();
        let Some(hash) = parts.next() else { continue };
        let Some(name_raw) = parts.next() else { continue };
        let name = name_raw.trim_start_matches('*').trim_start_matches("./");
        if name == artifact_name || Path::new(name).file_name().and_then(|s| s.to_str()) == Some(artifact_name) {
            return Ok(hash.to_ascii_lowercase());
        }
    }
    Err(OtaError::ArtifactNotInManifest(artifact_name.to_string()))
}

pub fn sha256_hex(bytes: &[u8]) -> String {
    hex::encode(Sha256::digest(bytes))
}

/// Writes `artifact_bytes` to `<current_bin>.new`, runs `<current_bin>.new --self-check`,
/// and atomically swaps `<current_bin>` -> `<current_bin>.prev` and `<current_bin>.new` -> `<current_bin>`.
pub async fn stage_verify_and_swap(
    current_bin: &Path,
    artifact_bytes: &[u8],
    expected_sha256: &str,
    target_version: &str,
    self_check_timeout: Duration,
) -> Result<OtaSwapReport, OtaError> {
    let actual_sha = sha256_hex(artifact_bytes);
    let expected_norm = expected_sha256.trim().to_ascii_lowercase();
    if actual_sha != expected_norm {
        return Err(OtaError::ChecksumMismatch {
            expected: expected_norm,
            actual: actual_sha,
        });
    }

    let new_path = sibling_with_suffix(current_bin, ".new");
    let prev_path = sibling_with_suffix(current_bin, ".prev");

    write_executable(&new_path, artifact_bytes)?;

    // Run `<bin>.new --self-check` BEFORE replacing the live binary.
    let check_res = tokio::time::timeout(
        self_check_timeout,
        Command::new(&new_path).arg("--self-check").output(),
    )
    .await;

    match check_res {
        Ok(Ok(output)) if output.status.success() => {}
        Ok(Ok(output)) => {
            let _ = std::fs::remove_file(&new_path);
            let stderr = String::from_utf8_lossy(&output.stderr);
            return Err(OtaError::SelfCheckFailed(format!(
                "exit {}: {}",
                output.status,
                stderr.trim()
            )));
        }
        Ok(Err(e)) => {
            let _ = std::fs::remove_file(&new_path);
            return Err(OtaError::SelfCheckFailed(e.to_string()));
        }
        Err(_) => {
            let _ = std::fs::remove_file(&new_path);
            return Err(OtaError::SelfCheckFailed(format!(
                "timed out after {self_check_timeout:?}"
            )));
        }
    }

    // Preserve previous binary as `<bin>.prev`, then atomically rename `<bin>.new` -> `<bin>`.
    if current_bin.exists() {
        if prev_path.exists() {
            let _ = std::fs::remove_file(&prev_path);
        }
        std::fs::rename(current_bin, &prev_path)?;
    }
    if let Err(err) = std::fs::rename(&new_path, current_bin) {
        // Best-effort restore if the final rename failed.
        if prev_path.exists() && !current_bin.exists() {
            let _ = std::fs::rename(&prev_path, current_bin);
        }
        return Err(OtaError::Io(err));
    }

    Ok(OtaSwapReport {
        target_version: target_version.to_string(),
        binary_path: current_bin.to_path_buf(),
        backup_path: prev_path,
        sha256: actual_sha,
    })
}

/// Atomically restores `<bin>.prev` back to `<bin>`.
pub fn rollback_to_prev(current_bin: &Path) -> Result<(), OtaError> {
    let prev_path = sibling_with_suffix(current_bin, ".prev");
    if !prev_path.exists() {
        return Err(OtaError::Io(std::io::Error::new(
            std::io::ErrorKind::NotFound,
            "no .prev binary to roll back to",
        )));
    }
    std::fs::rename(&prev_path, current_bin)?;
    Ok(())
}

/// Runs a post-swap health check callback; on failure, automatically rolls back `<bin>.prev` -> `<bin>`.
pub async fn verify_post_swap_or_rollback<F, Fut>(
    current_bin: &Path,
    health_check: F,
) -> Result<(), OtaError>
where
    F: FnOnce() -> Fut,
    Fut: std::future::Future<Output = Result<(), String>>,
{
    match health_check().await {
        Ok(()) => Ok(()),
        Err(reason) => {
            rollback_to_prev(current_bin)?;
            Err(OtaError::RolledBack(reason))
        }
    }
}

/// End-to-end verified OTA pipeline:
/// 1. Downloads (or uses inline) `SHA256SUMS` and verifies its Ed25519 signature against `release_pubkey_hex`.
/// 2. Confirms `expected_sha256` matches the signed `SHA256SUMS` entry for the artifact.
/// 3. Downloads artifact over rustls HTTPS, stages `<bin>.new`, executes `--self-check`, and swaps preserving `<bin>.prev`.
pub async fn execute_ota_update(
    release_pubkey_hex: &str,
    current_bin: &Path,
    req: &OtaUpdateRequest,
) -> Result<OtaSwapReport, OtaError> {
    if release_pubkey_hex.trim().is_empty() {
        return Err(OtaError::ReleaseKeyMissing);
    }

    let http = reqwest::Client::builder()
        .timeout(Duration::from_secs(120))
        .build()
        .map_err(|e| OtaError::Download(e.to_string()))?;

    let artifact_url = url::Url::parse(&req.artifact_url)
        .map_err(|e| OtaError::Download(format!("invalid artifact_url: {e}")))?;
    if artifact_url.scheme() != "https" && artifact_url.host_str() != Some("127.0.0.1") && artifact_url.host_str() != Some("localhost") {
        return Err(OtaError::Download("OTA artifact_url must use https".into()));
    }
    let artifact_name = artifact_url
        .path_segments()
        .and_then(|mut s| s.next_back())
        .filter(|s| !s.is_empty())
        .ok_or_else(|| OtaError::Download("artifact_url missing filename".into()))?
        .to_string();

    let manifest_text = match &req.sha256sums_text {
        Some(text) if !text.trim().is_empty() => text.clone(),
        _ => {
            let sums_url = match &req.sha256sums_url {
                Some(u) if !u.trim().is_empty() => {
                    let parsed = url::Url::parse(u)
                        .map_err(|e| OtaError::Download(format!("invalid sha256sums_url: {e}")))?;
                    if parsed.scheme() != "https"
                        && parsed.host_str() != Some("127.0.0.1")
                        && parsed.host_str() != Some("localhost")
                    {
                        return Err(OtaError::Download("OTA sha256sums_url must use https".into()));
                    }
                    u.clone()
                }
                _ => {
                    let mut base = artifact_url.clone();
                    base.path_segments_mut()
                        .map_err(|_| OtaError::Download("cannot derive SHA256SUMS url".into()))?
                        .pop()
                        .push("SHA256SUMS");
                    base.to_string()
                }
            };
            let resp = http
                .get(&sums_url)
                .send()
                .await
                .map_err(|e| OtaError::Download(format!("fetch SHA256SUMS: {e}")))?;
            if !resp.status().is_success() {
                return Err(OtaError::Download(format!(
                    "fetch SHA256SUMS HTTP {}",
                    resp.status()
                )));
            }
            resp.text()
                .await
                .map_err(|e| OtaError::Download(format!("read SHA256SUMS: {e}")))?
        }
    };

    verify_sha256sums_signature(
        release_pubkey_hex,
        manifest_text.as_bytes(),
        &req.release_signature_hex,
    )?;

    let manifest_sha = lookup_checksum_in_manifest(&manifest_text, &artifact_name)?;
    if manifest_sha != req.expected_sha256.trim().to_ascii_lowercase() {
        return Err(OtaError::ChecksumMismatch {
            expected: manifest_sha,
            actual: req.expected_sha256.trim().to_ascii_lowercase(),
        });
    }

    let resp = http
        .get(&req.artifact_url)
        .send()
        .await
        .map_err(|e| OtaError::Download(format!("fetch artifact: {e}")))?;
    if !resp.status().is_success() {
        return Err(OtaError::Download(format!(
            "fetch artifact HTTP {}",
            resp.status()
        )));
    }
    let bytes = resp
        .bytes()
        .await
        .map_err(|e| OtaError::Download(format!("read artifact: {e}")))?;

    stage_verify_and_swap(
        current_bin,
        &bytes,
        &manifest_sha,
        &req.target_version,
        Duration::from_secs(15),
    )
    .await
}

fn sibling_with_suffix(path: &Path, suffix: &str) -> PathBuf {
    let mut os = path.as_os_str().to_os_string();
    os.push(suffix);
    PathBuf::from(os)
}

fn write_executable(path: &Path, bytes: &[u8]) -> Result<(), std::io::Error> {
    #[cfg(unix)]
    {
        use std::io::Write;
        use std::os::unix::fs::OpenOptionsExt;
        let mut f = std::fs::OpenOptions::new()
            .create(true)
            .truncate(true)
            .write(true)
            .mode(0o755)
            .open(path)?;
        f.write_all(bytes)?;
        f.sync_all()?;
        Ok(())
    }
    #[cfg(not(unix))]
    {
        std::fs::write(path, bytes)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use ed25519_dalek::{Signer, SigningKey};

    #[test]
    fn ed25519_sha256sums_verification_rejects_tamper() {
        let key = SigningKey::from_bytes(&[11u8; 32]);
        let pk_hex = hex::encode(key.verifying_key().to_bytes());
        let manifest = b"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa  kira-daemon-linux-amd64\n";
        let sig_hex = hex::encode(key.sign(manifest).to_bytes());

        assert!(verify_sha256sums_signature(&pk_hex, manifest, &sig_hex).is_ok());

        let tampered = b"bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb  kira-daemon-linux-amd64\n";
        assert!(matches!(
            verify_sha256sums_signature(&pk_hex, tampered, &sig_hex),
            Err(OtaError::InvalidSignature(_))
        ));

        let sha = lookup_checksum_in_manifest(
            std::str::from_utf8(manifest).unwrap(),
            "kira-daemon-linux-amd64",
        )
        .unwrap();
        assert_eq!(sha, "a".repeat(64));
    }

    #[tokio::test]
    async fn self_check_atomic_swap_and_watchdog_rollback() {
        let dir = tempfile::tempdir().unwrap();
        let bin = dir.path().join("kira-daemon");

        let v1 = b"#!/bin/sh\necho v1\nexit 0\n";
        write_executable(&bin, v1).unwrap();

        // Failing --self-check binary must NOT replace v1.
        let bad_v2 = b"#!/bin/sh\necho broken >&2\nexit 1\n";
        let bad_sha = sha256_hex(bad_v2);
        let err = stage_verify_and_swap(&bin, bad_v2, &bad_sha, "0.2.0-bad", Duration::from_secs(5))
            .await
            .unwrap_err();
        assert!(matches!(err, OtaError::SelfCheckFailed(_)));
        assert_eq!(std::fs::read(&bin).unwrap(), v1);
        assert!(!sibling_with_suffix(&bin, ".new").exists());

        // Passing --self-check binary swaps atomically and preserves .prev.
        let good_v2 = b"#!/bin/sh\necho v2-ok\nexit 0\n";
        let good_sha = sha256_hex(good_v2);
        let report =
            stage_verify_and_swap(&bin, good_v2, &good_sha, "0.2.0", Duration::from_secs(5))
                .await
                .expect("swap ok");
        assert_eq!(std::fs::read(&bin).unwrap(), good_v2);
        assert_eq!(std::fs::read(&report.backup_path).unwrap(), v1);

        // Watchdog health failure rolls back .prev -> live binary.
        let rb = verify_post_swap_or_rollback(&bin, || async {
            Err("health probe refused".to_string())
        })
        .await;
        assert!(matches!(rb, Err(OtaError::RolledBack(_))));
        assert_eq!(std::fs::read(&bin).unwrap(), v1);
    }
}
