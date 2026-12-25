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
    #[error("release URL is not an official Kira release origin: {0}")]
    UntrustedReleaseUrl(String),
    #[error("unsupported host OS/architecture for automatic release asset: {0}")]
    UnsupportedPlatform(String),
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

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct GithubSelfUpdateReport {
    pub from_version: String,
    pub to_version: String,
    pub tag: String,
    pub asset_name: String,
    pub sha256: String,
    pub already_latest: bool,
    pub backup_path: Option<PathBuf>,
}

const OFFICIAL_GITHUB_REPO: &str = "kira-bots/kirabot";

/// Returns the expected GitHub Release binary filename for the host OS/architecture.
pub fn expected_release_asset_name() -> Option<&'static str> {
    match (std::env::consts::OS, std::env::consts::ARCH) {
        ("linux", "x86_64") => Some("kira-daemon-x86_64-unknown-linux-musl"),
        ("linux", "aarch64") => Some("kira-daemon-aarch64-unknown-linux-musl"),
        ("macos", "aarch64") => Some("kira-daemon-aarch64-apple-darwin"),
        ("macos", "x86_64") => Some("kira-daemon-x86_64-apple-darwin"),
        _ => None,
    }
}

/// Restricts self-update downloads strictly to official GitHub release origins for `kira-bots/kirabot`.
pub fn validate_official_release_url(url_str: &str, allow_loopback: bool) -> Result<url::Url, OtaError> {
    let parsed = url::Url::parse(url_str)
        .map_err(|e| OtaError::UntrustedReleaseUrl(format!("invalid url: {e}")))?;
    if !parsed.username().is_empty() || parsed.password().is_some() {
        return Err(OtaError::UntrustedReleaseUrl(
            "release URL must not embed userinfo credentials".into(),
        ));
    }
    let host = parsed.host_str().unwrap_or_default().to_ascii_lowercase();
    if allow_loopback && (host == "127.0.0.1" || host == "localhost") {
        return Ok(parsed);
    }
    if parsed.scheme() != "https" {
        return Err(OtaError::UntrustedReleaseUrl(format!("must use https: {url_str}")));
    }
    match host.as_str() {
        "github.com" => {
            if parsed.path().starts_with(&format!("/{OFFICIAL_GITHUB_REPO}/releases/download/")) {
                Ok(parsed)
            } else {
                Err(OtaError::UntrustedReleaseUrl(format!("unexpected github path: {}", parsed.path())))
            }
        }
        "objects.githubusercontent.com" | "release-assets.githubusercontent.com" => {
            if parsed.path().len() > 1 {
                Ok(parsed)
            } else {
                Err(OtaError::UntrustedReleaseUrl(format!(
                    "unexpected asset path on '{host}'"
                )))
            }
        }
        _ => Err(OtaError::UntrustedReleaseUrl(format!("disallowed host '{host}'"))),
    }
}

fn build_official_ota_http_client(
    user_agent: Option<String>,
    allow_loopback: bool,
) -> Result<reqwest::Client, OtaError> {
    let policy = reqwest::redirect::Policy::custom(move |attempt| {
        if attempt.previous().len() >= 5 {
            return attempt.error("too many OTA redirects");
        }
        match validate_official_release_url(attempt.url().as_str(), allow_loopback) {
            Ok(_) => attempt.follow(),
            Err(err) => attempt.error(err),
        }
    });
    let mut builder = reqwest::Client::builder()
        .timeout(Duration::from_secs(120))
        .redirect(policy);
    if let Some(ua) = user_agent {
        builder = builder.user_agent(ua);
    }
    builder
        .build()
        .map_err(|e| OtaError::Download(e.to_string()))
}

#[derive(Debug, Deserialize)]
struct GithubReleaseDto {
    tag_name: String,
    #[serde(default)]
    assets: Vec<GithubAssetDto>,
}

#[derive(Debug, Deserialize)]
struct GithubAssetDto {
    name: String,
    browser_download_url: String,
}

/// Signed-RPC self-update from official `kira-bots/kirabot` GitHub Releases:
/// 1. Requires a configured Ed25519 `release_pubkey_hex`.
/// 2. Queries GitHub Release metadata (latest or explicit `requested_tag`).
/// 3. Validates official release asset URLs (`github.com/kira-bots/kirabot/releases/download/...`)
///    and re-validates every HTTP redirect hop against the HTTPS host allowlist.
/// 4. Fetches `SHA256SUMS` + `SHA256SUMS.sig`, verifies Ed25519 signature BEFORE downloading or
///    executing `--self-check`, verifies SHA-256 digest & `--self-check`, and atomically swaps
///    `<current_bin>` while preserving `<current_bin>.prev` and all data.
pub async fn execute_github_self_update(
    release_pubkey_hex: &str,
    current_bin: &Path,
    current_version: &str,
    requested_tag: Option<&str>,
    api_base_override: Option<&str>,
    asset_name_override: Option<&str>,
) -> Result<GithubSelfUpdateReport, OtaError> {
    if release_pubkey_hex.trim().is_empty() {
        return Err(OtaError::ReleaseKeyMissing);
    }
    let asset_name: String = asset_name_override
        .map(str::to_string)
        .or_else(|| expected_release_asset_name().map(str::to_string))
        .ok_or_else(|| {
            OtaError::UnsupportedPlatform(format!("{}/{}", std::env::consts::OS, std::env::consts::ARCH))
        })?;
    let allow_loopback = api_base_override.is_some();
    let api_base = api_base_override
        .unwrap_or("https://api.github.com")
        .trim_end_matches('/');

    let clean_tag = requested_tag
        .map(|s| s.trim())
        .filter(|s| !s.is_empty());
    if let Some(tag) = clean_tag {
        if !tag.chars().all(|c| c.is_ascii_alphanumeric() || matches!(c, '.' | '-' | '_')) {
            return Err(OtaError::Download(format!("invalid release tag '{tag}'")));
        }
    }
    let meta_url = match clean_tag {
        Some(tag) => format!("{api_base}/repos/{OFFICIAL_GITHUB_REPO}/releases/tags/{tag}"),
        None => format!("{api_base}/repos/{OFFICIAL_GITHUB_REPO}/releases/latest"),
    };

    let http = build_official_ota_http_client(
        Some(format!("kira-daemon/{current_version}")),
        allow_loopback,
    )?;

    let meta_resp = http
        .get(&meta_url)
        .header("Accept", "application/vnd.github+json")
        .send()
        .await
        .map_err(|e| OtaError::Download(format!("fetch release metadata: {e}")))?;
    if !meta_resp.status().is_success() {
        return Err(OtaError::Download(format!(
            "fetch release metadata HTTP {}",
            meta_resp.status()
        )));
    }
    let release: GithubReleaseDto = meta_resp
        .json()
        .await
        .map_err(|e| OtaError::Download(format!("parse release metadata: {e}")))?;
    let target_version = release
        .tag_name
        .trim()
        .trim_start_matches("daemon-v")
        .trim_start_matches('v')
        .to_string();

    if clean_tag.is_none() && target_version == current_version.trim() {
        return Ok(GithubSelfUpdateReport {
            from_version: current_version.to_string(),
            to_version: target_version,
            tag: release.tag_name,
            asset_name: asset_name.clone(),
            sha256: String::new(),
            already_latest: true,
            backup_path: None,
        });
    }

    let bin_asset = release
        .assets
        .iter()
        .find(|a| a.name == asset_name)
        .ok_or_else(|| OtaError::Download(format!("release {} missing asset '{}'", release.tag_name, asset_name)))?;
    let sums_asset = release
        .assets
        .iter()
        .find(|a| a.name == "SHA256SUMS")
        .ok_or_else(|| OtaError::Download(format!("release {} missing SHA256SUMS", release.tag_name)))?;
    let sig_asset = release
        .assets
        .iter()
        .find(|a| a.name == "SHA256SUMS.sig")
        .ok_or_else(|| {
            OtaError::InvalidSignature(format!(
                "release {} missing SHA256SUMS.sig Ed25519 signature",
                release.tag_name
            ))
        })?;

    let bin_url = validate_official_release_url(&bin_asset.browser_download_url, allow_loopback)?;
    let sums_url = validate_official_release_url(&sums_asset.browser_download_url, allow_loopback)?;
    let sig_url = validate_official_release_url(&sig_asset.browser_download_url, allow_loopback)?;

    let sums_resp = http
        .get(sums_url)
        .send()
        .await
        .map_err(|e| OtaError::Download(format!("fetch SHA256SUMS: {e}")))?;
    if !sums_resp.status().is_success() {
        return Err(OtaError::Download(format!("fetch SHA256SUMS HTTP {}", sums_resp.status())));
    }
    let manifest_bytes = sums_resp
        .bytes()
        .await
        .map_err(|e| OtaError::Download(format!("read SHA256SUMS: {e}")))?;

    let sig_resp = http
        .get(sig_url)
        .send()
        .await
        .map_err(|e| OtaError::Download(format!("fetch SHA256SUMS.sig: {e}")))?;
    if !sig_resp.status().is_success() {
        return Err(OtaError::Download(format!(
            "fetch SHA256SUMS.sig HTTP {}",
            sig_resp.status()
        )));
    }
    let sig_bytes = sig_resp
        .bytes()
        .await
        .map_err(|e| OtaError::Download(format!("read SHA256SUMS.sig: {e}")))?;
    let sig_hex = if sig_bytes.len() == 64 {
        hex::encode(&sig_bytes)
    } else {
        String::from_utf8_lossy(&sig_bytes).trim().to_string()
    };

    // Cryptographic gate: verify detached Ed25519 signature over raw SHA256SUMS bytes BEFORE
    // downloading or executing `--self-check` on any release binary.
    verify_sha256sums_signature(release_pubkey_hex, &manifest_bytes, &sig_hex)?;

    let manifest_text = String::from_utf8(manifest_bytes.to_vec())
        .map_err(|e| OtaError::Download(format!("invalid UTF-8 in SHA256SUMS: {e}")))?;
    let expected_sha = lookup_checksum_in_manifest(&manifest_text, &asset_name)?;

    let bin_resp = http
        .get(bin_url)
        .send()
        .await
        .map_err(|e| OtaError::Download(format!("fetch release binary: {e}")))?;
    if !bin_resp.status().is_success() {
        return Err(OtaError::Download(format!("fetch release binary HTTP {}", bin_resp.status())));
    }
    let bin_bytes = bin_resp
        .bytes()
        .await
        .map_err(|e| OtaError::Download(format!("read release binary: {e}")))?;

    let swap = stage_verify_and_swap(
        current_bin,
        &bin_bytes,
        &expected_sha,
        &target_version,
        Duration::from_secs(20),
    )
    .await?;

    Ok(GithubSelfUpdateReport {
        from_version: current_version.to_string(),
        to_version: target_version,
        tag: release.tag_name,
        asset_name: asset_name.to_string(),
        sha256: swap.sha256,
        already_latest: false,
        backup_path: Some(swap.backup_path),
    })
}

fn exec_replacement_binary(binary_path: PathBuf, orig_args: Vec<std::ffi::OsString>) {
    #[cfg(unix)]
    {
        use std::os::unix::process::CommandExt;
        let err = std::process::Command::new(&binary_path).args(&orig_args).exec();
        tracing::error!(error = %err, bin = %binary_path.display(), "daemon self-update exec failed");
        std::process::exit(1);
    }
    #[cfg(not(unix))]
    {
        let _ = std::process::Command::new(&binary_path).args(&orig_args).spawn();
        std::process::exit(0);
    }
}

/// Replaces the current daemon process in-place with the newly swapped binary after a brief delay
/// so the RPC response flushes cleanly back to the mobile client. Preserves PID, CLI args, and data dir.
pub fn schedule_self_restart(binary_path: PathBuf) {
    schedule_self_restart_with_cleanup(binary_path, || async {});
}

/// Replaces the current daemon process in-place after flushing the RPC response and executing a bounded
/// graceful shutdown callback (stopping MCP children, hibernating/sealing browser profiles, and
/// checkpointing SQLite WAL) before invoking `exec()`.
pub fn schedule_self_restart_with_cleanup<F, Fut>(binary_path: PathBuf, cleanup: F)
where
    F: FnOnce() -> Fut + Send + 'static,
    Fut: std::future::Future<Output = ()> + Send + 'static,
{
    let orig_args: Vec<std::ffi::OsString> = std::env::args_os().skip(1).collect();
    if let Ok(handle) = tokio::runtime::Handle::try_current() {
        handle.spawn(async move {
            tokio::time::sleep(Duration::from_millis(650)).await;
            if tokio::time::timeout(Duration::from_secs(15), cleanup())
                .await
                .is_err()
            {
                tracing::warn!(
                    "OTA pre-restart graceful shutdown timed out after 15s; proceeding with exec"
                );
            }
            std::thread::spawn(move || exec_replacement_binary(binary_path, orig_args));
        });
    } else {
        std::thread::spawn(move || {
            std::thread::sleep(Duration::from_millis(650));
            exec_replacement_binary(binary_path, orig_args);
        });
    }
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
    // On Linux, concurrent fork/exec in another thread can transiently hold a write fd open
    // on the newly-written executable (ETXTBSY / os error 26); retry briefly on that errno.
    let mut attempt = 0u8;
    let check_res = loop {
        let res = tokio::time::timeout(
            self_check_timeout,
            Command::new(&new_path).arg("--self-check").output(),
        )
        .await;
        match res {
            Ok(Err(ref e)) if e.raw_os_error() == Some(26) && attempt < 5 => {
                attempt += 1;
                tokio::time::sleep(Duration::from_millis(25 * u64::from(attempt))).await;
            }
            other => break other,
        }
    };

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

    // Preserve previous binary as `<bin>.prev` first (without unlinking `<bin>`), then perform
    // a single atomic POSIX rename `<bin>.new` -> `<bin>` with zero missing-binary window.
    if current_bin.exists() {
        let prev_tmp = sibling_with_suffix(current_bin, ".prev.tmp");
        let _ = std::fs::remove_file(&prev_tmp);
        if std::fs::hard_link(current_bin, &prev_tmp).is_err() {
            std::fs::copy(current_bin, &prev_tmp)?;
        }
        std::fs::rename(&prev_tmp, &prev_path)?;
    }
    if let Err(err) = std::fs::rename(&new_path, current_bin) {
        let _ = std::fs::remove_file(&new_path);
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

    let allow_loopback = cfg!(test);
    let http = build_official_ota_http_client(None, allow_loopback)?;

    let artifact_url = validate_official_release_url(&req.artifact_url, allow_loopback)?;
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
                    validate_official_release_url(u, allow_loopback)?.to_string()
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

    #[test]
    fn official_release_url_validator_blocks_untrusted_hosts_and_cleartext() {
        assert!(validate_official_release_url(
            "https://github.com/kira-bots/kirabot/releases/download/daemon-v0.2.2/kira-daemon-x86_64-unknown-linux-musl",
            false
        )
        .is_ok());
        assert!(validate_official_release_url(
            "https://objects.githubusercontent.com/github-production-release-asset/123",
            false
        )
        .is_ok());
        assert!(matches!(
            validate_official_release_url(
                "http://github.com/kira-bots/kirabot/releases/download/daemon-v0.2.2/bin",
                false
            ),
            Err(OtaError::UntrustedReleaseUrl(_))
        ));
        assert!(matches!(
            validate_official_release_url(
                "https://evil.example.com/kira-bots/kirabot/releases/download/daemon-v0.2.2/bin",
                false
            ),
            Err(OtaError::UntrustedReleaseUrl(_))
        ));
        assert!(matches!(
            validate_official_release_url(
                "https://github.com/other-org/other-repo/releases/download/v1/bin",
                false
            ),
            Err(OtaError::UntrustedReleaseUrl(_))
        ));
    }

    #[tokio::test]
    async fn github_self_update_verifies_ed25519_sig_sha256_self_check_and_swaps_atomically() {
        use axum::{routing::get, Router};
        use tokio::net::TcpListener;

        let dir = tempfile::tempdir().unwrap();
        let bin = dir.path().join("kira-daemon");
        let v1 = b"#!/bin/sh\necho old-v0.2.1\nexit 0\n";
        write_executable(&bin, v1).unwrap();

        let signing_key = SigningKey::from_bytes(&[77u8; 32]);
        let pubkey_hex = hex::encode(signing_key.verifying_key().to_bytes());

        let v2: &'static [u8] = b"#!/bin/sh\necho new-v0.2.2\nexit 0\n";
        let v2_sha = sha256_hex(v2);
        let sums = format!("{v2_sha}  kira-daemon-test-bin\n");
        let sums_sig_hex = hex::encode(signing_key.sign(sums.as_bytes()).to_bytes());

        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();
        let base = format!("http://{addr}");
        let meta = serde_json::json!({
            "tag_name": "daemon-v0.2.2",
            "assets": [
                { "name": "kira-daemon-test-bin", "browser_download_url": format!("{base}/dl/bin") },
                { "name": "SHA256SUMS", "browser_download_url": format!("{base}/dl/SHA256SUMS") },
                { "name": "SHA256SUMS.sig", "browser_download_url": format!("{base}/dl/SHA256SUMS.sig") }
            ]
        })
        .to_string();

        let app = Router::new()
            .route(
                "/repos/kira-bots/kirabot/releases/latest",
                get({
                    let m = meta.clone();
                    move || async move { m }
                }),
            )
            .route(
                "/dl/SHA256SUMS",
                get({
                    let s = sums.clone();
                    move || async move { s }
                }),
            )
            .route(
                "/dl/SHA256SUMS.sig",
                get({
                    let sig = sums_sig_hex.clone();
                    move || async move { sig }
                }),
            )
            .route("/dl/bin", get(move || async move { v2 }));

        let srv = tokio::spawn(async move {
            let _ = axum::serve(listener, app).await;
        });

        // Empty release pubkey must fail immediately before network/execution.
        let missing_key_err = execute_github_self_update(
            "",
            &bin,
            "0.2.1",
            None,
            Some(&base),
            Some("kira-daemon-test-bin"),
        )
        .await
        .unwrap_err();
        assert!(matches!(missing_key_err, OtaError::ReleaseKeyMissing));

        // Wrong pubkey must reject signature BEFORE executing --self-check or swapping.
        let wrong_key = SigningKey::from_bytes(&[99u8; 32]);
        let wrong_pk_hex = hex::encode(wrong_key.verifying_key().to_bytes());
        let bad_sig_err = execute_github_self_update(
            &wrong_pk_hex,
            &bin,
            "0.2.1",
            None,
            Some(&base),
            Some("kira-daemon-test-bin"),
        )
        .await
        .unwrap_err();
        assert!(matches!(bad_sig_err, OtaError::InvalidSignature(_)));
        assert_eq!(std::fs::read(&bin).unwrap(), v1);

        let report = execute_github_self_update(
            &pubkey_hex,
            &bin,
            "0.2.1",
            None,
            Some(&base),
            Some("kira-daemon-test-bin"),
        )
        .await
        .expect("self-update succeeds");

        assert!(!report.already_latest);
        assert_eq!(report.from_version, "0.2.1");
        assert_eq!(report.to_version, "0.2.2");
        assert_eq!(report.sha256, v2_sha);
        assert_eq!(std::fs::read(&bin).unwrap(), v2);
        assert_eq!(std::fs::read(report.backup_path.unwrap()).unwrap(), v1);

        // Calling again when already on 0.2.2 returns already_latest=true without swapping.
        let second = execute_github_self_update(
            &pubkey_hex,
            &bin,
            "0.2.2",
            None,
            Some(&base),
            Some("kira-daemon-test-bin"),
        )
        .await
        .expect("already latest");
        assert!(second.already_latest);

        srv.abort();
    }
}
