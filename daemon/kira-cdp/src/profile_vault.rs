//! Per-`(space_id, profile_id)` isolated encrypted browser profile vault.
//!
//! Supports two backends:
//! - `Gocryptfs`: on-demand FUSE mount on bare Linux VPS hosts (`/dev/fuse` + `gocryptfs`).
//! - `EncryptedTarTmpfs`: pure-Rust envelope-encrypted `XChaCha20-Poly1305` `tar` archive
//!   unpacked into `tmpfs` (for unprivileged Docker containers and non-FUSE hosts).
//!
//! Keys are derived per `(space_id, profile_id)` via HKDF-SHA256 from a 32-byte master key.
//! Deletion performs instant crypto-shredding by overwriting the wrapped DEK / `gocryptfs.conf`
//! before unlinking.

use std::fs::{self, File, OpenOptions};
use std::io::{Cursor, Read, Seek, SeekFrom, Write};
use std::os::unix::fs::{OpenOptionsExt, PermissionsExt};
use std::path::{Component, Path, PathBuf};
use std::process::{Command, Stdio};

use chacha20poly1305::aead::{Aead, KeyInit, Payload};
use chacha20poly1305::{XChaCha20Poly1305, XNonce};
use hkdf::Hkdf;
use rand::rngs::OsRng;
use rand::RngCore;
use sha2::Sha256;
use thiserror::Error;
use zeroize::{Zeroize, ZeroizeOnDrop, Zeroizing};

const ARCHIVE_MAGIC: &[u8; 8] = b"KIRAPRF2";
const NONCE_LEN: usize = 24;
const WRAPPED_DEK_LEN: usize = 32 + 16; // 32-byte DEK + 16-byte Poly1305 tag
const HEADER_LEN: usize = 8 + NONCE_LEN + WRAPPED_DEK_LEN + NONCE_LEN;

const TRANSIENT_EXCLUDES: &[&str] = &[
    "SingletonLock",
    "SingletonCookie",
    "SingletonSocket",
    "DevToolsActivePort",
    "Cache",
    "Code Cache",
    "GPUCache",
    "GPUPersistentCache",
    "GrShaderCache",
    "ShaderCache",
    "GraphiteDawnCache",
    "DawnWebGPUCache",
    "DawnGraphiteCache",
    "Crashpad",
    "Service Worker",
    "component_crx_cache",
    "WasmTtsEngine",
    "CertificateRevocation",
    "OnDeviceHeadSuggestModel",
    "ActorSafetyLists",
    "hyphen-data",
    "ZxcvbnData",
    "OptimizationHints",
    "OptimizationGuideModelsManifest",
    "Subresource Filter",
    "PKIMetadata",
    "Crowd Deny",
    "SafetyTips",
    "Safe Browsing",
    "WidevineCdm",
    "BrowserMetrics",
    "BrowserMetrics-spare.pma",
    "FirstPartySetsPreloaded",
    "MEIPreload",
    "TrustTokenKeyCommitments",
    "FileTypePolicies",
    "SSLErrorAssistant",
    "OriginTrials",
];

#[derive(Debug, Error)]
pub enum VaultError {
    #[error("invalid profile identifier: {0}")]
    InvalidId(String),
    #[error("profile I/O error: {0}")]
    Io(#[from] std::io::Error),
    #[error("cryptographic failure: {0}")]
    Crypto(String),
    #[error("unsafe archive entry path: {0}")]
    UnsafeArchivePath(String),
    #[error("gocryptfs command failed: {0}")]
    Gocryptfs(String),
}

/// 32-byte vault master secret, zeroized automatically on drop.
#[derive(Clone, Zeroize, ZeroizeOnDrop)]
pub struct VaultMasterKey([u8; 32]);

impl VaultMasterKey {
    pub fn from_bytes(bytes: [u8; 32]) -> Self {
        Self(bytes)
    }

    pub fn generate() -> Self {
        let mut bytes = [0u8; 32];
        OsRng.fill_bytes(&mut bytes);
        Self(bytes)
    }

    pub fn as_bytes(&self) -> &[u8; 32] {
        &self.0
    }
}

#[derive(Zeroize, ZeroizeOnDrop)]
struct DerivedKey([u8; 32]);

/// Validated `(space_id, profile_id)` composite key preventing path traversal.
#[derive(Debug, Clone, PartialEq, Eq, Hash)]
pub struct ProfileKey {
    space_id: String,
    profile_id: String,
}

impl ProfileKey {
    pub fn new(space_id: impl Into<String>, profile_id: impl Into<String>) -> Result<Self, VaultError> {
        let space_id = space_id.into();
        let profile_id = profile_id.into();
        validate_segment(&space_id)?;
        validate_segment(&profile_id)?;
        Ok(Self {
            space_id,
            profile_id,
        })
    }

    pub fn space_id(&self) -> &str {
        &self.space_id
    }

    pub fn profile_id(&self) -> &str {
        &self.profile_id
    }
}

fn validate_segment(seg: &str) -> Result<(), VaultError> {
    if seg.is_empty()
        || seg.len() > 64
        || !seg
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || b == b'-' || b == b'_')
    {
        return Err(VaultError::InvalidId(seg.to_string()));
    }
    Ok(())
}

/// Storage backend mode for encrypted browser profiles.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum VaultBackend {
    /// Prefer `gocryptfs` when `/dev/fuse` and `gocryptfs` are usable; otherwise fall back to `EncryptedTarTmpfs`.
    Auto,
    /// Bare Linux VPS FUSE encryption via `gocryptfs`.
    Gocryptfs,
    /// Pure-Rust `XChaCha20-Poly1305` encrypted `tar` archive unpacked into ephemeral `tmpfs`.
    EncryptedTarTmpfs,
}

/// Handle to a currently mounted / unpacked browser profile ready to pass to Chrome.
#[derive(Debug, Clone)]
pub struct MountedProfile {
    pub key: ProfileKey,
    pub backend: VaultBackend,
    pub user_data_dir: PathBuf,
    pub disk_cache_dir: PathBuf,
    archive_path: PathBuf,
    pub cipher_dir: PathBuf,
}

/// Manages per-`(space_id, profile_id)` isolated encrypted profiles.
pub struct ProfileVault {
    vault_root: PathBuf,
    tmpfs_root: PathBuf,
    master_key: VaultMasterKey,
    backend: VaultBackend,
}

impl ProfileVault {
    pub fn new(
        vault_root: impl Into<PathBuf>,
        tmpfs_root: impl Into<PathBuf>,
        master_key: VaultMasterKey,
        backend: VaultBackend,
    ) -> Result<Self, VaultError> {
        let vault_root = vault_root.into();
        let tmpfs_root = tmpfs_root.into();
        ensure_dir_0700(&vault_root)?;
        ensure_dir_0700(&tmpfs_root)?;
        Ok(Self {
            vault_root,
            tmpfs_root,
            master_key,
            backend,
        })
    }

    /// Returns the runtime root directory (on the daemon's own data filesystem) for ephemeral browser scratch/tmp.
    pub fn runtime_root(&self) -> &Path {
        &self.tmpfs_root
    }

    pub fn effective_backend(&self) -> VaultBackend {
        match self.backend {
            VaultBackend::Auto => {
                if Self::is_gocryptfs_available() {
                    VaultBackend::Gocryptfs
                } else {
                    VaultBackend::EncryptedTarTmpfs
                }
            }
            explicit => explicit,
        }
    }

    pub fn is_gocryptfs_available() -> bool {
        Path::new("/dev/fuse").exists()
            && binary_in_path("gocryptfs")
            && (binary_in_path("fusermount3") || binary_in_path("fusermount"))
    }

    /// Mounts or unpacks the encrypted profile for `(space_id, profile_id)` into ephemeral storage.
    pub fn open_profile(&self, key: &ProfileKey) -> Result<MountedProfile, VaultError> {
        let backend = self.effective_backend();
        let mut nonce_hex = [0u8; 8];
        OsRng.fill_bytes(&mut nonce_hex);
        let suffix = hex::encode(nonce_hex);

        let runtime_space = self.tmpfs_root.join(key.space_id());
        ensure_dir_0700(&runtime_space)?;
        let disk_cache_dir = runtime_space.join(format!("{}-{suffix}-cache", key.profile_id()));
        ensure_dir_0700(&disk_cache_dir)?;

        let archive_path = self.archive_path(key);
        let cipher_dir = self.gocryptfs_cipher_dir(key);

        match backend {
            VaultBackend::EncryptedTarTmpfs | VaultBackend::Auto => {
                let user_data_dir = runtime_space.join(format!("{}-{suffix}-profile", key.profile_id()));
                ensure_dir_0700(&user_data_dir)?;
                if archive_path.exists() {
                    self.unpack_encrypted_tar(key, &archive_path, &user_data_dir)?;
                }
                Ok(MountedProfile {
                    key: key.clone(),
                    backend: VaultBackend::EncryptedTarTmpfs,
                    user_data_dir,
                    disk_cache_dir,
                    archive_path,
                    cipher_dir,
                })
            }
            VaultBackend::Gocryptfs => {
                let user_data_dir = runtime_space.join(format!("{}-{suffix}-mnt", key.profile_id()));
                ensure_dir_0700(&user_data_dir)?;
                self.mount_gocryptfs(key, &cipher_dir, &user_data_dir)?;
                Ok(MountedProfile {
                    key: key.clone(),
                    backend: VaultBackend::Gocryptfs,
                    user_data_dir,
                    disk_cache_dir,
                    archive_path,
                    cipher_dir,
                })
            }
        }
    }

    /// Seals a mounted profile back to encrypted storage and wipes ephemeral runtime directories.
    pub fn seal_profile(&self, mounted: &MountedProfile) -> Result<(), VaultError> {
        match mounted.backend {
            VaultBackend::EncryptedTarTmpfs | VaultBackend::Auto => {
                if mounted.user_data_dir.exists() {
                    self.pack_encrypted_tar(&mounted.key, &mounted.user_data_dir, &mounted.archive_path)?;
                    let _ = fs::remove_dir_all(&mounted.user_data_dir);
                }
            }
            VaultBackend::Gocryptfs => {
                unmount_gocryptfs(&mounted.user_data_dir)?;
                let _ = fs::remove_dir(&mounted.user_data_dir);
            }
        }
        if mounted.disk_cache_dir.exists() {
            let _ = fs::remove_dir_all(&mounted.disk_cache_dir);
        }
        Ok(())
    }

    /// Performs instant cryptographic erasure (crypto-shred) of the profile's wrapped DEK / cipher header.
    pub fn delete_profile(&self, key: &ProfileKey, active: Option<&MountedProfile>) -> Result<(), VaultError> {
        if let Some(m) = active {
            if m.backend == VaultBackend::Gocryptfs && m.user_data_dir.exists() {
                let _ = unmount_gocryptfs(&m.user_data_dir);
            }
            let _ = fs::remove_dir_all(&m.user_data_dir);
            let _ = fs::remove_dir_all(&m.disk_cache_dir);
        }

        let archive = self.archive_path(key);
        if archive.exists() {
            crypto_shred_file(&archive)?;
        }

        let cipher_dir = self.gocryptfs_cipher_dir(key);
        if cipher_dir.exists() {
            let conf = cipher_dir.join("gocryptfs.conf");
            if conf.exists() {
                crypto_shred_file(&conf)?;
            }
            let _ = fs::remove_dir_all(&cipher_dir);
        }

        Ok(())
    }

    pub fn profile_exists(&self, key: &ProfileKey) -> bool {
        self.archive_path(key).exists() || self.gocryptfs_cipher_dir(key).join("gocryptfs.conf").exists()
    }

    pub fn archive_path(&self, key: &ProfileKey) -> PathBuf {
        self.vault_root
            .join("archives")
            .join(key.space_id())
            .join(format!("{}.kira-profile.enc", key.profile_id()))
    }

    fn gocryptfs_cipher_dir(&self, key: &ProfileKey) -> PathBuf {
        self.vault_root
            .join("gocryptfs")
            .join(key.space_id())
            .join(key.profile_id())
    }

    fn derive_kek(&self, key: &ProfileKey) -> Result<DerivedKey, VaultError> {
        let hk = Hkdf::<Sha256>::new(Some(b"kira-cdp-profile-vault-v2"), self.master_key.as_bytes());
        let info = format!("kek:space={}/profile={}", key.space_id(), key.profile_id());
        let mut okm = [0u8; 32];
        hk.expand(info.as_bytes(), &mut okm)
            .map_err(|e| VaultError::Crypto(format!("hkdf expand failed: {e}")))?;
        Ok(DerivedKey(okm))
    }

    fn derive_gocryptfs_passphrase(&self, key: &ProfileKey) -> Result<Zeroizing<String>, VaultError> {
        let hk = Hkdf::<Sha256>::new(Some(b"kira-cdp-gocryptfs-v1"), self.master_key.as_bytes());
        let info = format!("gocryptfs:space={}/profile={}", key.space_id(), key.profile_id());
        let mut okm = Zeroizing::new([0u8; 32]);
        hk.expand(info.as_bytes(), &mut *okm)
            .map_err(|e| VaultError::Crypto(format!("hkdf expand failed: {e}")))?;
        Ok(Zeroizing::new(hex::encode(&*okm)))
    }

    fn profile_aad(key: &ProfileKey) -> Vec<u8> {
        let mut aad = Vec::with_capacity(16 + key.space_id().len() + key.profile_id().len());
        aad.extend_from_slice(ARCHIVE_MAGIC);
        aad.extend_from_slice(&(key.space_id().len() as u32).to_be_bytes());
        aad.extend_from_slice(key.space_id().as_bytes());
        aad.extend_from_slice(&(key.profile_id().len() as u32).to_be_bytes());
        aad.extend_from_slice(key.profile_id().as_bytes());
        aad
    }

    fn pack_encrypted_tar(
        &self,
        key: &ProfileKey,
        src_dir: &Path,
        dest_archive: &Path,
    ) -> Result<(), VaultError> {
        if let Some(parent) = dest_archive.parent() {
            ensure_dir_0700(parent)?;
        }

        // 1. Build uncompressed tar in memory, excluding ephemeral lock/cache paths.
        let mut tar_buf = Zeroizing::new(Vec::new());
        {
            let mut builder = tar::Builder::new(&mut *tar_buf);
            append_dir_filtered(&mut builder, src_dir, Path::new(""))?;
            builder.finish()?;
        }

        // 2. Generate a fresh 32-byte per-seal DEK and wrap it with the HKDF-derived KEK.
        let kek = self.derive_kek(key)?;
        let aad = Self::profile_aad(key);

        let mut dek = Zeroizing::new([0u8; 32]);
        OsRng.fill_bytes(&mut *dek);

        let mut kek_nonce_bytes = [0u8; NONCE_LEN];
        OsRng.fill_bytes(&mut kek_nonce_bytes);
        let kek_cipher = XChaCha20Poly1305::new((&kek.0).into());
        let wrapped_dek = kek_cipher
            .encrypt(
                XNonce::from_slice(&kek_nonce_bytes),
                Payload {
                    msg: &*dek,
                    aad: &aad,
                },
            )
            .map_err(|e| VaultError::Crypto(format!("DEK wrap failed: {e}")))?;

        let mut payload_nonce_bytes = [0u8; NONCE_LEN];
        OsRng.fill_bytes(&mut payload_nonce_bytes);
        let dek_cipher = XChaCha20Poly1305::new((&*dek).into());
        let ciphertext = dek_cipher
            .encrypt(
                XNonce::from_slice(&payload_nonce_bytes),
                Payload {
                    msg: tar_buf.as_slice(),
                    aad: &aad,
                },
            )
            .map_err(|e| VaultError::Crypto(format!("archive encryption failed: {e}")))?;
        drop(dek);
        drop(tar_buf);

        // 3. Write atomically to a unique temp file created directly with 0600 permissions.
        let mut tmp_rand = [0u8; 8];
        OsRng.fill_bytes(&mut tmp_rand);
        let tmp_path = dest_archive.with_extension(format!("kira-profile.{}.tmp", hex::encode(tmp_rand)));
        let write_res: Result<(), std::io::Error> = (|| {
            let mut f = OpenOptions::new()
                .create_new(true)
                .write(true)
                .mode(0o600)
                .open(&tmp_path)?;
            f.write_all(ARCHIVE_MAGIC)?;
            f.write_all(&kek_nonce_bytes)?;
            f.write_all(&wrapped_dek)?;
            f.write_all(&payload_nonce_bytes)?;
            f.write_all(&ciphertext)?;
            f.sync_all()?;
            Ok(())
        })();
        if let Err(err) = write_res {
            let _ = fs::remove_file(&tmp_path);
            return Err(VaultError::Io(err));
        }
        fs::rename(&tmp_path, dest_archive)?;
        Ok(())
    }

    fn unpack_encrypted_tar(
        &self,
        key: &ProfileKey,
        archive_path: &Path,
        dest_dir: &Path,
    ) -> Result<(), VaultError> {
        let mut raw = Vec::new();
        File::open(archive_path)?.read_to_end(&mut raw)?;
        if raw.len() < HEADER_LEN + 16 {
            return Err(VaultError::Crypto("truncated profile archive".to_string()));
        }
        if &raw[0..8] != ARCHIVE_MAGIC {
            return Err(VaultError::Crypto("invalid profile archive magic".to_string()));
        }

        let kek_nonce = &raw[8..8 + NONCE_LEN];
        let wrapped_dek = &raw[8 + NONCE_LEN..8 + NONCE_LEN + WRAPPED_DEK_LEN];
        let payload_nonce = &raw[8 + NONCE_LEN + WRAPPED_DEK_LEN..HEADER_LEN];
        let ciphertext = &raw[HEADER_LEN..];

        let kek = self.derive_kek(key)?;
        let aad = Self::profile_aad(key);

        let kek_cipher = XChaCha20Poly1305::new((&kek.0).into());
        let dek_vec = Zeroizing::new(
            kek_cipher
                .decrypt(
                    XNonce::from_slice(kek_nonce),
                    Payload {
                        msg: wrapped_dek,
                        aad: &aad,
                    },
                )
                .map_err(|_| VaultError::Crypto("DEK authentication failed (wrong key or tampered profile)".into()))?,
        );
        if dek_vec.len() != 32 {
            return Err(VaultError::Crypto("invalid unwrapped DEK length".into()));
        }

        let dek_cipher = XChaCha20Poly1305::new_from_slice(&dek_vec)
            .map_err(|e| VaultError::Crypto(format!("invalid DEK: {e}")))?;
        drop(dek_vec);

        let tar_bytes = Zeroizing::new(
            dek_cipher
                .decrypt(
                    XNonce::from_slice(payload_nonce),
                    Payload {
                        msg: ciphertext,
                        aad: &aad,
                    },
                )
                .map_err(|_| VaultError::Crypto("archive decryption failed (corrupted or tampered)".into()))?,
        );

        let mut archive = tar::Archive::new(Cursor::new(tar_bytes.as_slice()));
        for entry_res in archive.entries()? {
            let mut entry = entry_res?;
            let rel_path = entry.path()?.into_owned();
            validate_safe_relative_path(&rel_path)?;
            let entry_type = entry.header().entry_type();
            if !matches!(entry_type, tar::EntryType::Regular | tar::EntryType::Directory) {
                return Err(VaultError::UnsafeArchivePath(rel_path.display().to_string()));
            }
            let out_path = dest_dir.join(&rel_path);
            if entry_type == tar::EntryType::Directory {
                fs::create_dir_all(&out_path)?;
            } else {
                if let Some(parent) = out_path.parent() {
                    fs::create_dir_all(parent)?;
                }
                entry.unpack(&out_path)?;
            }
        }
        Ok(())
    }

    fn mount_gocryptfs(
        &self,
        key: &ProfileKey,
        cipher_dir: &Path,
        mount_dir: &Path,
    ) -> Result<(), VaultError> {
        ensure_dir_0700(cipher_dir)?;
        let passphrase = self.derive_gocryptfs_passphrase(key)?;
        if !cipher_dir.join("gocryptfs.conf").exists() {
            run_gocryptfs_with_pass(&["-init", "-q", "-passfile", "/dev/stdin"], cipher_dir, None, &passphrase)?;
        }
        run_gocryptfs_with_pass(
            &["-q", "-passfile", "/dev/stdin"],
            cipher_dir,
            Some(mount_dir),
            &passphrase,
        )
    }
}

fn run_gocryptfs_with_pass(
    flags: &[&str],
    cipher_dir: &Path,
    mount_dir: Option<&Path>,
    passphrase: &str,
) -> Result<(), VaultError> {
    let mut cmd = Command::new("gocryptfs");
    cmd.args(flags).arg(cipher_dir);
    if let Some(m) = mount_dir {
        cmd.arg(m);
    }
    let mut child = cmd
        .stdin(Stdio::piped())
        .stdout(Stdio::null())
        .stderr(Stdio::piped())
        .spawn()
        .map_err(|e| VaultError::Gocryptfs(e.to_string()))?;
    if let Some(mut stdin) = child.stdin.take() {
        stdin.write_all(passphrase.as_bytes())?;
        stdin.write_all(b"\n")?;
    }
    let out = child.wait_with_output()?;
    if !out.status.success() {
        return Err(VaultError::Gocryptfs(
            String::from_utf8_lossy(&out.stderr).trim().to_string(),
        ));
    }
    Ok(())
}

fn unmount_gocryptfs(mount_dir: &Path) -> Result<(), VaultError> {
    let bin = if binary_in_path("fusermount3") {
        "fusermount3"
    } else {
        "fusermount"
    };
    let out = Command::new(bin)
        .arg("-u")
        .arg(mount_dir)
        .output()
        .map_err(|e| VaultError::Gocryptfs(e.to_string()))?;
    if !out.status.success() {
        return Err(VaultError::Gocryptfs(
            String::from_utf8_lossy(&out.stderr).trim().to_string(),
        ));
    }
    Ok(())
}

fn append_dir_filtered<W: Write>(
    builder: &mut tar::Builder<W>,
    base: &Path,
    rel: &Path,
) -> Result<(), VaultError> {
    let current = base.join(rel);
    for entry_res in fs::read_dir(&current)? {
        let entry = entry_res?;
        let name = entry.file_name();
        let name_str = name.to_string_lossy();
        if TRANSIENT_EXCLUDES.iter().any(|&ex| ex == name_str) {
            continue;
        }
        let child_rel = rel.join(&name);
        let meta = fs::symlink_metadata(entry.path())?;
        if meta.file_type().is_symlink() {
            continue;
        }
        if meta.is_dir() {
            builder.append_dir(&child_rel, entry.path())?;
            append_dir_filtered(builder, base, &child_rel)?;
        } else if meta.is_file() {
            builder.append_path_with_name(entry.path(), &child_rel)?;
        }
    }
    Ok(())
}

fn validate_safe_relative_path(path: &Path) -> Result<(), VaultError> {
    for comp in path.components() {
        match comp {
            Component::Normal(_) | Component::CurDir => {}
            Component::ParentDir | Component::RootDir | Component::Prefix(_) => {
                return Err(VaultError::UnsafeArchivePath(path.display().to_string()));
            }
        }
    }
    Ok(())
}

/// Overwrites the key header (up to 4096 bytes) with CSPRNG bytes + zeros, fsyncs, and removes the file.
fn crypto_shred_file(path: &Path) -> Result<(), VaultError> {
    if let Ok(mut file) = OpenOptions::new().write(true).open(path) {
        let len = file.metadata().map(|m| m.len()).unwrap_or(0).min(4096) as usize;
        if len > 0 {
            let mut noise = vec![0u8; len];
            OsRng.fill_bytes(&mut noise);
            let _ = file.seek(SeekFrom::Start(0));
            let _ = file.write_all(&noise);
            let _ = file.sync_all();
            noise.fill(0);
            let _ = file.seek(SeekFrom::Start(0));
            let _ = file.write_all(&noise);
            let _ = file.sync_all();
        }
    }
    let _ = fs::remove_file(path);
    Ok(())
}

fn ensure_dir_0700(path: &Path) -> Result<(), VaultError> {
    fs::create_dir_all(path)?;
    fs::set_permissions(path, fs::Permissions::from_mode(0o700))?;
    Ok(())
}

fn binary_in_path(name: &str) -> bool {
    std::env::var_os("PATH")
        .map(|paths| {
            std::env::split_paths(&paths).any(|dir| {
                let candidate = dir.join(name);
                candidate.is_file()
            })
        })
        .unwrap_or(false)
}

#[cfg(test)]
mod tests {
    use super::*;
    use tempfile::TempDir;

    #[test]
    fn rejects_invalid_or_traversal_profile_keys() {
        assert!(ProfileKey::new("../evil", "default").is_err());
        assert!(ProfileKey::new("space1", "a/b").is_err());
        assert!(ProfileKey::new("", "default").is_err());
        assert!(ProfileKey::new("space_1", "profile-a").is_ok());
    }

    #[test]
    fn encrypted_tar_roundtrip_isolation_and_crypto_shred() {
        let vault_tmp = TempDir::new().unwrap();
        let runtime_tmp = TempDir::new().unwrap();
        let master = VaultMasterKey::generate();
        let vault = ProfileVault::new(
            vault_tmp.path(),
            runtime_tmp.path(),
            master.clone(),
            VaultBackend::EncryptedTarTmpfs,
        )
        .unwrap();

        let key_a = ProfileKey::new("space_work", "prof_main").unwrap();
        let key_b = ProfileKey::new("space_personal", "prof_main").unwrap();

        // 1. Open fresh profile, write cookie DB + transient lock file, and seal
        let mounted = vault.open_profile(&key_a).unwrap();
        fs::create_dir_all(mounted.user_data_dir.join("Default")).unwrap();
        fs::write(
            mounted.user_data_dir.join("Default/Cookies"),
            b"SESSION_TOKEN_SECRET_XYZ",
        )
        .unwrap();
        // Transient lock file should be skipped on seal
        fs::write(mounted.user_data_dir.join("SingletonLock"), b"pid").unwrap();
        vault.seal_profile(&mounted).unwrap();

        // Ephemeral working dir and cache dir are gone after seal
        assert!(!mounted.user_data_dir.exists());
        assert!(!mounted.disk_cache_dir.exists());
        assert!(vault.profile_exists(&key_a));

        // Plaintext secret MUST NOT appear in encrypted archive on disk
        let raw_cipher = fs::read(vault.archive_path(&key_a)).unwrap();
        assert!(!raw_cipher
            .windows(b"SESSION_TOKEN_SECRET_XYZ".len())
            .any(|w| w == b"SESSION_TOKEN_SECRET_XYZ"));

        // 2. Re-open and verify persisted cookie file is restored and SingletonLock excluded
        let reopened = vault.open_profile(&key_a).unwrap();
        let restored = fs::read(reopened.user_data_dir.join("Default/Cookies")).unwrap();
        assert_eq!(restored, b"SESSION_TOKEN_SECRET_XYZ");
        assert!(!reopened.user_data_dir.join("SingletonLock").exists());

        // 3. Cross-space swap MUST fail AEAD verification (different HKDF KEK & AAD)
        let swapped_path = vault.archive_path(&key_b);
        fs::create_dir_all(swapped_path.parent().unwrap()).unwrap();
        fs::copy(vault.archive_path(&key_a), &swapped_path).unwrap();
        let err = vault.open_profile(&key_b).unwrap_err();
        assert!(matches!(err, VaultError::Crypto(_)));

        // 4. Wrong master key MUST fail AEAD verification
        let wrong_vault = ProfileVault::new(
            vault_tmp.path(),
            runtime_tmp.path(),
            VaultMasterKey::generate(),
            VaultBackend::EncryptedTarTmpfs,
        )
        .unwrap();
        assert!(matches!(
            wrong_vault.open_profile(&key_a),
            Err(VaultError::Crypto(_))
        ));

        // 5. Crypto-shred deletes archive and active ephemeral dirs instantly
        vault.delete_profile(&key_a, Some(&reopened)).unwrap();
        assert!(!vault.profile_exists(&key_a));
        assert!(!reopened.user_data_dir.exists());
        assert!(!reopened.disk_cache_dir.exists());
    }
}
