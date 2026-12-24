use argon2::{Algorithm, Argon2, Params, Version};
use base64::engine::general_purpose::STANDARD as B64;
use base64::Engine;
use blake2::digest::{consts::U32, Mac};
use blake2::Blake2bMac;
use chacha20poly1305::aead::{Aead, KeyInit, Payload};
use chacha20poly1305::{Key, XChaCha20Poly1305, XNonce};
use ed25519_dalek::{Signature, Signer, SigningKey, Verifier, VerifyingKey};
use rand::rngs::OsRng;
use rand::RngCore;
use rcgen::{CertificateParams, DistinguishedName, DnType, KeyPair, PKCS_ECDSA_P256_SHA256};
use secrecy::{ExposeSecret, SecretBox};
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use std::collections::HashMap;
use std::path::Path;
use std::sync::Mutex;
use std::time::{Duration, SystemTime, UNIX_EPOCH};
use thiserror::Error;
use zeroize::{Zeroize, Zeroizing};

pub const PAIRING_NONCE_TTL_SECS: i64 = 300; // 5 minutes
pub const REQUEST_CLOCK_SKEW_SECS: i64 = 300; // ±5 minutes
pub const NONCE_REPLAY_WINDOW_SECS: i64 = 600;

#[derive(Debug, Error)]
pub enum CryptoError {
    #[error("I/O error: {0}")]
    Io(#[from] std::io::Error),
    #[error("TLS certificate generation failed: {0}")]
    TlsGen(String),
    #[error("invalid key material: {0}")]
    InvalidKey(String),
    #[error("signature verification failed: {0}")]
    InvalidSignature(String),
    #[error("vault is locked")]
    VaultLocked,
    #[error("vault encryption/decryption failed")]
    AeadFailed,
    #[error("pairing nonce is invalid, expired, or already used")]
    InvalidPairingNonce,
    #[error("request timestamp outside allowed clock skew window")]
    TimestampSkew,
    #[error("replayed request nonce")]
    ReplayDetected,
    #[error("K_presence custody is forbidden on kira-daemon")]
    PresenceKeyForbidden,
}

/// Persistent Ed25519 host identity for `kira-daemon`.
/// INVARIANT: `kira-daemon` NEVER holds `K_presence` (the user's mobile biometric/passkey root key).
pub struct HostIdentity {
    signing_key: SigningKey,
    pub node_id: String,
    pub pubkey_hex: String,
}

impl HostIdentity {
    pub fn load_or_generate(path: &Path) -> Result<Self, CryptoError> {
        if path.exists() {
            let raw = Zeroizing::new(std::fs::read_to_string(path)?);
            let seed_bytes = Zeroizing::new(
                hex::decode(raw.trim())
                    .map_err(|e| CryptoError::InvalidKey(format!("host key hex: {e}")))?,
            );
            if seed_bytes.len() != 32 {
                return Err(CryptoError::InvalidKey(
                    "host identity seed must be 32 bytes".into(),
                ));
            }
            let mut seed = Zeroizing::new([0u8; 32]);
            seed.copy_from_slice(&seed_bytes);
            return Ok(Self::from_seed(*seed));
        }

        if let Some(parent) = path.parent() {
            std::fs::create_dir_all(parent)?;
        }
        let mut seed = Zeroizing::new([0u8; 32]);
        OsRng.fill_bytes(&mut *seed);
        let hex_seed = Zeroizing::new(hex::encode(&*seed));
        write_secret_file(path, hex_seed.as_bytes())?;
        Ok(Self::from_seed(*seed))
    }

    pub fn from_seed(seed: [u8; 32]) -> Self {
        let signing_key = SigningKey::from_bytes(&seed);
        let pubkey_bytes = signing_key.verifying_key().to_bytes();
        let pubkey_hex = hex::encode(pubkey_bytes);
        let digest = Sha256::digest(pubkey_bytes);
        let node_id = format!("node_{}", &hex::encode(digest)[..16]);
        Self {
            signing_key,
            node_id,
            pubkey_hex,
        }
    }

    pub fn sign(&self, message: &[u8]) -> String {
        let sig = self.signing_key.sign(message);
        hex::encode(sig.to_bytes())
    }

    pub fn verifying_key(&self) -> VerifyingKey {
        self.signing_key.verifying_key()
    }

    /// Returns the canonical X25519 clamped scalar matching libsodium `crypto_sign_ed25519_sk_to_curve25519`.
    pub fn x25519_secret_bytes(&self) -> Zeroizing<[u8; 32]> {
        Zeroizing::new(self.signing_key.to_scalar_bytes())
    }
}

/// Converts a 32-byte Ed25519 public key into its canonical Montgomery X25519 u-coordinate
/// (byte-for-byte identical to libsodium `crypto_sign_ed25519_pk_to_curve25519`).
pub fn ed25519_pk_to_x25519(pubkey_bytes: &[u8; 32]) -> Result<[u8; 32], CryptoError> {
    let vk = VerifyingKey::from_bytes(pubkey_bytes)
        .map_err(|e| CryptoError::InvalidKey(format!("ed25519 verifying key: {e}")))?;
    Ok(vk.to_montgomery().to_bytes())
}

/// Computes RFC 7748 X25519 shared secret `sk * pk` (matching libsodium `crypto_scalarmult`),
/// rejecting low-order public keys that yield the all-zero shared secret.
pub fn x25519_shared_secret(sk: &[u8; 32], pk: &[u8; 32]) -> Result<[u8; 32], CryptoError> {
    let shared = curve25519_dalek::montgomery::MontgomeryPoint(*pk)
        .mul_clamped(*sk)
        .to_bytes();
    let mut acc = 0u8;
    for &b in &shared {
        acc |= b;
    }
    if acc == 0 {
        return Err(CryptoError::InvalidKey(
            "low-order X25519 public key produced all-zero shared secret".into(),
        ));
    }
    Ok(shared)
}

/// Computes X25519 public key `sk * basepoint` (matching libsodium `crypto_scalarmult_base`).
pub fn x25519_public_key(sk: &[u8; 32]) -> [u8; 32] {
    curve25519_dalek::montgomery::MontgomeryPoint::mul_base_clamped(*sk).to_bytes()
}

/// Self-signed TLS certificate + SPKI SHA-256 fingerprint for SPKI-pinned TLS (`EgressPurpose.DAEMON`).
#[derive(Clone)]
pub struct TlsMaterial {
    pub cert_pem: String,
    pub key_pem: Zeroizing<String>,
    pub cert_der: Vec<u8>,
    pub spki_sha256: String,
}

impl TlsMaterial {
    pub fn load_or_generate(
        cert_path: &Path,
        key_path: &Path,
        node_id: &str,
        sans: &[String],
        allow_regenerate: bool,
    ) -> Result<Self, CryptoError> {
        if cert_path.exists() && key_path.exists() {
            let cert_pem = std::fs::read_to_string(cert_path)?;
            let key_pem = Zeroizing::new(std::fs::read_to_string(key_path)?);
            let cert_der = pem_to_der(&cert_pem)?;
            let covers_all = cert_covers_sans(&cert_der, sans)?;
            if covers_all || !allow_regenerate {
                if !covers_all {
                    tracing::warn!(
                        "existing TLS certificate is missing requested SANs, keeping existing cert to preserve paired device SPKI pins"
                    );
                }
                let spki_sha256 = compute_spki_sha256(&cert_der)?;
                return Ok(Self {
                    cert_pem,
                    key_pem,
                    cert_der,
                    spki_sha256,
                });
            }
            tracing::info!("regenerating TLS certificate to include updated SANs");
        }

        let generated = Self::generate(node_id, sans)?;
        if let Some(parent) = cert_path.parent() {
            std::fs::create_dir_all(parent)?;
        }
        std::fs::write(cert_path, generated.cert_pem.as_bytes())?;
        write_secret_file(key_path, generated.key_pem.as_bytes())?;
        Ok(generated)
    }

    pub fn generate(node_id: &str, sans: &[String]) -> Result<Self, CryptoError> {
        let mut params = CertificateParams::new(sans.to_vec())
            .map_err(|e| CryptoError::TlsGen(e.to_string()))?;
        let mut dn = DistinguishedName::new();
        dn.push(DnType::CommonName, format!("kira-daemon-{node_id}"));
        dn.push(DnType::OrganizationName, "Kira Self-Hosted Daemon");
        params.distinguished_name = dn;
        params.not_before = rcgen::date_time_ymd(2025, 1, 1);
        params.not_after = rcgen::date_time_ymd(2035, 1, 1);

        let key_pair = KeyPair::generate_for(&PKCS_ECDSA_P256_SHA256)
            .map_err(|e| CryptoError::TlsGen(e.to_string()))?;
        let cert = params
            .self_signed(&key_pair)
            .map_err(|e| CryptoError::TlsGen(e.to_string()))?;

        let cert_der = cert.der().to_vec();
        let cert_pem = cert.pem();
        let key_pem = Zeroizing::new(key_pair.serialize_pem());
        let spki_sha256 = compute_spki_sha256(&cert_der)?;

        Ok(Self {
            cert_pem,
            key_pem,
            cert_der,
            spki_sha256,
        })
    }
}

/// Extracts the DER-encoded SubjectPublicKeyInfo from an X.509 certificate and returns lowercase SHA-256 hex.
pub fn compute_spki_sha256(cert_der: &[u8]) -> Result<String, CryptoError> {
    let (_, cert) = x509_parser::parse_x509_certificate(cert_der)
        .map_err(|e| CryptoError::TlsGen(format!("parse x509 DER: {e}")))?;
    let spki_raw = cert.tbs_certificate.subject_pki.raw;
    Ok(hex::encode(Sha256::digest(spki_raw)))
}

/// Checks whether the X.509 certificate's SAN extension contains every requested IP or DNS SAN.
pub fn cert_covers_sans(cert_der: &[u8], requested_sans: &[String]) -> Result<bool, CryptoError> {
    use std::collections::HashSet;
    use std::net::{IpAddr, Ipv4Addr, Ipv6Addr};
    use x509_parser::extensions::GeneralName;

    let (_, cert) = x509_parser::parse_x509_certificate(cert_der)
        .map_err(|e| CryptoError::TlsGen(format!("parse x509 DER: {e}")))?;

    let mut cert_dns: HashSet<String> = HashSet::new();
    let mut cert_ips: HashSet<IpAddr> = HashSet::new();

    if let Ok(Some(san_ext)) = cert.subject_alternative_name() {
        for name in &san_ext.value.general_names {
            match name {
                GeneralName::DNSName(dns) => {
                    cert_dns.insert(dns.trim_end_matches('.').to_ascii_lowercase());
                }
                GeneralName::IPAddress(bytes) => match bytes.len() {
                    4 => {
                        let arr: [u8; 4] = [bytes[0], bytes[1], bytes[2], bytes[3]];
                        cert_ips.insert(IpAddr::V4(Ipv4Addr::from(arr)));
                    }
                    16 => {
                        let mut arr = [0u8; 16];
                        arr.copy_from_slice(bytes);
                        cert_ips.insert(IpAddr::V6(Ipv6Addr::from(arr)));
                    }
                    _ => {}
                },
                _ => {}
            }
        }
    }

    for raw in requested_sans {
        let trimmed = raw.trim().trim_matches(|c| c == '[' || c == ']');
        if trimmed.is_empty() {
            continue;
        }
        if let Ok(ip) = trimmed.parse::<IpAddr>() {
            if !cert_ips.contains(&ip) {
                return Ok(false);
            }
        } else {
            let normalized = trimmed.trim_end_matches('.').to_ascii_lowercase();
            if !cert_dns.contains(&normalized) {
                return Ok(false);
            }
        }
    }
    Ok(true)
}

fn pem_to_der(pem: &str) -> Result<Vec<u8>, CryptoError> {
    let body: String = pem
        .lines()
        .filter(|line| !line.starts_with("-----"))
        .map(str::trim)
        .collect();
    B64.decode(body)
        .map_err(|e| CryptoError::TlsGen(format!("decode cert PEM: {e}")))
}

/// Wrapped vault metadata persisted to `vault.json`.
/// Never stores `K_presence`; wraps the daemon's own scoped vault master key (`K_vault`).
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct VaultMetadata {
    pub version: u32,
    pub mode: String, // "argon2id" or "local_key"
    pub salt_hex: String,
    pub argon2_m_kib: u32,
    pub argon2_t_cost: u32,
    pub argon2_p_cost: u32,
    pub wrapped_nonce_hex: String,
    pub wrapped_key_b64: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct SealedSecret {
    pub nonce_hex: String,
    pub ciphertext_b64: String,
}

/// XChaCha20-Poly1305 vault backed by BLAKE2b-256 domain-separated subkeys and Argon2id key wrapping.
/// Master key is held in `SecretBox` and zeroized on drop. Never stores or accepts `K_presence`.
pub struct DaemonVault {
    node_id: String,
    master_key: Mutex<Option<SecretBox<[u8; 32]>>>,
}

impl DaemonVault {
    pub fn new_unlocked(node_id: String, master_key: [u8; 32]) -> Self {
        Self {
            node_id,
            master_key: Mutex::new(Some(SecretBox::new(Box::new(master_key)))),
        }
    }

    pub fn new_locked(node_id: String) -> Self {
        Self {
            node_id,
            master_key: Mutex::new(None),
        }
    }

    /// Initializes a new passphrase-protected vault metadata file (Argon2id + XChaCha20-Poly1305).
    pub fn init_with_passphrase(
        node_id: &str,
        passphrase: &str,
        m_kib: u32,
        t_cost: u32,
        p_cost: u32,
    ) -> Result<(Self, VaultMetadata), CryptoError> {
        let mut salt = [0u8; 16];
        OsRng.fill_bytes(&mut salt);

        let mut kek = derive_argon2_key(passphrase, &salt, m_kib, t_cost, p_cost)?;
        let mut master = [0u8; 32];
        OsRng.fill_bytes(&mut master);

        let aad = format!("kira-daemon:vault-wrap:v1:{node_id}");
        let sealed = aead_encrypt(&kek, &master, aad.as_bytes())?;
        kek.zeroize();

        let meta = VaultMetadata {
            version: 1,
            mode: "argon2id".to_string(),
            salt_hex: hex::encode(salt),
            argon2_m_kib: m_kib,
            argon2_t_cost: t_cost,
            argon2_p_cost: p_cost,
            wrapped_nonce_hex: sealed.nonce_hex,
            wrapped_key_b64: sealed.ciphertext_b64,
        };

        let vault = Self::new_unlocked(node_id.to_string(), master);
        master.zeroize();
        Ok((vault, meta))
    }

    /// Unlocks a locked vault by verifying and unwrapping `VaultMetadata` with `passphrase`.
    pub fn unlock_with_passphrase(
        &self,
        meta: &VaultMetadata,
        passphrase: &str,
    ) -> Result<(), CryptoError> {
        let salt = hex::decode(&meta.salt_hex)
            .map_err(|e| CryptoError::InvalidKey(format!("salt hex: {e}")))?;
        let mut kek = derive_argon2_key(
            passphrase,
            &salt,
            meta.argon2_m_kib,
            meta.argon2_t_cost,
            meta.argon2_p_cost,
        )?;
        let aad = format!("kira-daemon:vault-wrap:v1:{}", self.node_id);
        let unwrapped = aead_decrypt(
            &kek,
            &SealedSecret {
                nonce_hex: meta.wrapped_nonce_hex.clone(),
                ciphertext_b64: meta.wrapped_key_b64.clone(),
            },
            aad.as_bytes(),
        );
        kek.zeroize();
        let plain = Zeroizing::new(unwrapped?);
        if plain.len() != 32 {
            return Err(CryptoError::InvalidKey("unwrapped vault key != 32B".into()));
        }
        let mut master = [0u8; 32];
        master.copy_from_slice(&plain);
        *self.master_key.lock().unwrap() = Some(SecretBox::new(Box::new(master)));
        master.zeroize();
        Ok(())
    }

    /// Loads or generates a local-node vault key file (`0600`) for headless auto-start deployments.
    /// If `vault.json` exists with `mode == "argon2id"`, returns a locked vault requiring `unlock`.
    pub fn load_or_init_local(data_dir: &Path, node_id: &str) -> Result<Self, CryptoError> {
        let meta_path = data_dir.join("vault.json");
        if meta_path.exists() {
            let meta: VaultMetadata = serde_json::from_str(&std::fs::read_to_string(&meta_path)?)
                .map_err(|e| CryptoError::InvalidKey(format!("vault.json: {e}")))?;
            if meta.mode == "argon2id" {
                return Ok(Self::new_locked(node_id.to_string()));
            }
        }
        let key_path = data_dir.join("vault_local.key");
        if key_path.exists() {
            let raw = Zeroizing::new(std::fs::read_to_string(&key_path)?);
            let bytes = Zeroizing::new(
                hex::decode(raw.trim())
                    .map_err(|e| CryptoError::InvalidKey(format!("vault_local.key: {e}")))?,
            );
            if bytes.len() != 32 {
                return Err(CryptoError::InvalidKey(
                    "vault_local.key must be 32 bytes".into(),
                ));
            }
            let mut key = [0u8; 32];
            key.copy_from_slice(&bytes);
            let vault = Self::new_unlocked(node_id.to_string(), key);
            key.zeroize();
            return Ok(vault);
        }

        std::fs::create_dir_all(data_dir)?;
        let mut key = [0u8; 32];
        OsRng.fill_bytes(&mut key);
        let hex_key = Zeroizing::new(hex::encode(key));
        write_secret_file(&key_path, hex_key.as_bytes())?;
        let vault = Self::new_unlocked(node_id.to_string(), key);
        key.zeroize();
        Ok(vault)
    }

    pub fn is_unlocked(&self) -> bool {
        self.master_key.lock().unwrap().is_some()
    }

    pub fn lock(&self) {
        *self.master_key.lock().unwrap() = None;
    }

    /// Encrypts a scoped vault grant (BYOK API key or hosted MCP env JSON).
    /// Explicitly rejects any grant attempting to store `K_presence`.
    pub fn seal_grant(
        &self,
        grant_id: &str,
        scope: &str,
        plaintext: &[u8],
    ) -> Result<SealedSecret, CryptoError> {
        if scope.eq_ignore_ascii_case("k_presence")
            || scope.to_ascii_lowercase().contains("presence")
            || grant_id.to_ascii_lowercase().contains("k_presence")
        {
            return Err(CryptoError::PresenceKeyForbidden);
        }
        let subkey = self.derive_subkey(grant_id, scope)?;
        let aad = format!("kira-daemon:grant:v1:{}:{}:{}", self.node_id, scope, grant_id);
        aead_encrypt(&subkey, plaintext, aad.as_bytes())
    }

    pub fn open_grant(
        &self,
        grant_id: &str,
        scope: &str,
        sealed: &SealedSecret,
    ) -> Result<Zeroizing<Vec<u8>>, CryptoError> {
        let subkey = self.derive_subkey(grant_id, scope)?;
        let aad = format!("kira-daemon:grant:v1:{}:{}:{}", self.node_id, scope, grant_id);
        let pt = aead_decrypt(&subkey, sealed, aad.as_bytes())?;
        Ok(Zeroizing::new(pt))
    }

    pub fn derive_subkey(&self, grant_id: &str, scope: &str) -> Result<Zeroizing<[u8; 32]>, CryptoError> {
        let guard = self.master_key.lock().unwrap();
        let master = guard.as_ref().ok_or(CryptoError::VaultLocked)?;
        let context = format!("kira-daemon:subkey:v1:{}:{}:{}", self.node_id, scope, grant_id);
        derive_blake2b_subkey(master.expose_secret(), context.as_bytes())
    }
}

/// Keyed BLAKE2b-256 domain-separated subkey derivation (matches Kira's `SymmetricCrypto.deriveSubkey`).
pub fn derive_blake2b_subkey(
    master_key: &[u8; 32],
    context: &[u8],
) -> Result<Zeroizing<[u8; 32]>, CryptoError> {
    let mut mac = <Blake2bMac<U32> as Mac>::new_from_slice(master_key)
        .map_err(|_| CryptoError::InvalidKey("blake2b key init".into()))?;
    mac.update(context);
    let out = mac.finalize().into_bytes();
    let mut key = Zeroizing::new([0u8; 32]);
    key.copy_from_slice(&out);
    Ok(key)
}

pub fn derive_argon2_key(
    passphrase: &str,
    salt: &[u8],
    m_kib: u32,
    t_cost: u32,
    p_cost: u32,
) -> Result<Zeroizing<[u8; 32]>, CryptoError> {
    let params = Params::new(m_kib, t_cost, p_cost, Some(32))
        .map_err(|e| CryptoError::InvalidKey(format!("argon2 params: {e}")))?;
    let argon2 = Argon2::new(Algorithm::Argon2id, Version::V0x13, params);
    let mut out = Zeroizing::new([0u8; 32]);
    argon2
        .hash_password_into(passphrase.as_bytes(), salt, &mut *out)
        .map_err(|e| CryptoError::InvalidKey(format!("argon2 hash: {e}")))?;
    Ok(out)
}

pub fn aead_encrypt(
    key: &[u8; 32],
    plaintext: &[u8],
    aad: &[u8],
) -> Result<SealedSecret, CryptoError> {
    let cipher = XChaCha20Poly1305::new(Key::from_slice(key));
    let mut nonce_bytes = [0u8; 24];
    OsRng.fill_bytes(&mut nonce_bytes);
    let nonce = XNonce::from_slice(&nonce_bytes);
    let ct = cipher
        .encrypt(nonce, Payload { msg: plaintext, aad })
        .map_err(|_| CryptoError::AeadFailed)?;
    Ok(SealedSecret {
        nonce_hex: hex::encode(nonce_bytes),
        ciphertext_b64: B64.encode(ct),
    })
}

pub fn aead_decrypt(
    key: &[u8; 32],
    sealed: &SealedSecret,
    aad: &[u8],
) -> Result<Vec<u8>, CryptoError> {
    let nonce_bytes = hex::decode(&sealed.nonce_hex).map_err(|_| CryptoError::AeadFailed)?;
    if nonce_bytes.len() != 24 {
        return Err(CryptoError::AeadFailed);
    }
    let ct = B64
        .decode(&sealed.ciphertext_b64)
        .map_err(|_| CryptoError::AeadFailed)?;
    let cipher = XChaCha20Poly1305::new(Key::from_slice(key));
    let nonce = XNonce::from_slice(&nonce_bytes);
    cipher
        .decrypt(nonce, Payload { msg: &ct, aad })
        .map_err(|_| CryptoError::AeadFailed)
}

/// Verifies an Ed25519 detached signature given lowercase/uppercase hex public key and signature.
pub fn verify_ed25519_hex(
    pubkey_hex: &str,
    message: &[u8],
    signature_hex: &str,
) -> Result<(), CryptoError> {
    let pk_bytes = hex::decode(pubkey_hex.trim())
        .map_err(|e| CryptoError::InvalidKey(format!("pubkey hex: {e}")))?;
    let pk_arr: [u8; 32] = pk_bytes
        .try_into()
        .map_err(|_| CryptoError::InvalidKey("Ed25519 pubkey must be 32 bytes".into()))?;
    let verifying_key = VerifyingKey::from_bytes(&pk_arr)
        .map_err(|e| CryptoError::InvalidKey(format!("Ed25519 pubkey: {e}")))?;

    let sig_bytes = hex::decode(signature_hex.trim())
        .map_err(|e| CryptoError::InvalidSignature(format!("sig hex: {e}")))?;
    let sig_arr: [u8; 64] = sig_bytes
        .try_into()
        .map_err(|_| CryptoError::InvalidSignature("Ed25519 signature must be 64 bytes".into()))?;
    let signature = Signature::from_bytes(&sig_arr);

    verifying_key
        .verify(message, &signature)
        .map_err(|e| CryptoError::InvalidSignature(e.to_string()))
}

/// Canonical signing input for HTTP requests (RFC 9421 / Ed25519 compatible).
/// Format: `METHOD\nPATH_AND_QUERY\nTIMESTAMP_SECS\nNONCE\nBODY_SHA256_HEX`
pub fn canonical_http_signing_input(
    method: &str,
    path_and_query: &str,
    timestamp_secs: i64,
    nonce: &str,
    body: &[u8],
) -> Vec<u8> {
    let body_hash = hex::encode(Sha256::digest(body));
    format!(
        "{}\n{}\n{}\n{}\n{}",
        method.to_ascii_uppercase(),
        path_and_query,
        timestamp_secs,
        nonce.trim(),
        body_hash
    )
    .into_bytes()
}

pub fn pairing_proof_message(node_id: &str, pairing_nonce: &str, device_id: &str) -> Vec<u8> {
    format!("kira-pair-v1\n{node_id}\n{pairing_nonce}\n{device_id}").into_bytes()
}

pub fn ws_challenge_message(node_id: &str, challenge_nonce: &str, device_id: &str) -> Vec<u8> {
    format!("kira-ws-v1\n{node_id}\n{challenge_nonce}\n{device_id}").into_bytes()
}

pub fn approval_decision_message(
    node_id: &str,
    effect_id: &str,
    decision: &str,
    timestamp_secs: i64,
) -> Vec<u8> {
    format!("kira-approval-v1\n{node_id}\n{effect_id}\n{decision}\n{timestamp_secs}").into_bytes()
}

/// Tracks 5-minute single-use pairing nonces in memory (plus persisted bootstrap nonce support).
#[derive(Debug, Clone)]
pub struct PairingNonceEntry {
    pub nonce: String,
    pub expires_at_secs: i64,
    pub consumed: bool,
}

pub struct PairingNonceStore {
    entries: Mutex<HashMap<String, PairingNonceEntry>>,
}

impl Default for PairingNonceStore {
    fn default() -> Self {
        Self::new()
    }
}

impl PairingNonceStore {
    pub fn new() -> Self {
        Self {
            entries: Mutex::new(HashMap::new()),
        }
    }

    pub fn mint(&self, now_secs: i64, ttl_secs: i64) -> PairingNonceEntry {
        let mut raw = [0u8; 32];
        OsRng.fill_bytes(&mut raw);
        let nonce = hex::encode(raw);
        let entry = PairingNonceEntry {
            nonce: nonce.clone(),
            expires_at_secs: now_secs + ttl_secs,
            consumed: false,
        };
        let mut map = self.entries.lock().unwrap();
        map.retain(|_, v| v.expires_at_secs >= now_secs && !v.consumed);
        map.insert(nonce, entry.clone());
        entry
    }

    pub fn insert_existing(&self, nonce: String, expires_at_secs: i64) {
        let mut map = self.entries.lock().unwrap();
        map.insert(
            nonce.clone(),
            PairingNonceEntry {
                nonce,
                expires_at_secs,
                consumed: false,
            },
        );
    }

    /// Atomically verifies and consumes a single-use pairing nonce.
    /// Any second attempt (replay) or expired attempt fails with `InvalidPairingNonce`.
    pub fn consume(&self, nonce: &str, now_secs: i64) -> Result<(), CryptoError> {
        let mut map = self.entries.lock().unwrap();
        let entry = map
            .get_mut(nonce)
            .ok_or(CryptoError::InvalidPairingNonce)?;
        if entry.consumed || now_secs > entry.expires_at_secs {
            return Err(CryptoError::InvalidPairingNonce);
        }
        entry.consumed = true;
        Ok(())
    }
}

/// Replay-protection nonce cache for signed HTTP requests.
pub struct RequestReplayGuard {
    seen: Mutex<HashMap<String, i64>>,
}

const MAX_REPLAY_CACHE_ENTRIES: usize = 16_384;

impl Default for RequestReplayGuard {
    fn default() -> Self {
        Self::new()
    }
}

impl RequestReplayGuard {
    pub fn new() -> Self {
        Self {
            seen: Mutex::new(HashMap::new()),
        }
    }

    pub fn check_and_record(
        &self,
        device_id: &str,
        nonce: &str,
        timestamp_secs: i64,
        now_secs: i64,
    ) -> Result<(), CryptoError> {
        if (now_secs - timestamp_secs).abs() > REQUEST_CLOCK_SKEW_SECS {
            return Err(CryptoError::TimestampSkew);
        }
        if nonce.trim().len() < 8 {
            return Err(CryptoError::InvalidSignature("nonce too short".into()));
        }
        let mut map = self.seen.lock().unwrap_or_else(|e| e.into_inner());
        let cutoff = now_secs - NONCE_REPLAY_WINDOW_SECS;
        if map.len() >= 4096 {
            map.retain(|_, ts| *ts >= cutoff);
        }
        let key = format!("{device_id}:{nonce}");
        if map.contains_key(&key) {
            return Err(CryptoError::ReplayDetected);
        }
        if map.len() >= MAX_REPLAY_CACHE_ENTRIES {
            map.retain(|_, ts| *ts >= cutoff);
            if map.len() >= MAX_REPLAY_CACHE_ENTRIES {
                return Err(CryptoError::ReplayDetected);
            }
        }
        map.insert(key, now_secs);
        Ok(())
    }
}

pub fn now_unix_secs() -> i64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .unwrap_or(Duration::ZERO)
        .as_secs() as i64
}

pub fn now_unix_millis() -> i64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .unwrap_or(Duration::ZERO)
        .as_millis() as i64
}

pub fn random_hex(num_bytes: usize) -> String {
    let mut buf = vec![0u8; num_bytes];
    OsRng.fill_bytes(&mut buf);
    hex::encode(buf)
}

/// Canonical JSON matching Kira's `CanonicalJson.canonicalize` (recursively sorted object keys, no extra whitespace).
pub fn canonical_json(value: &serde_json::Value) -> String {
    match value {
        serde_json::Value::Null => "null".to_string(),
        serde_json::Value::Bool(b) => {
            if *b {
                "true".to_string()
            } else {
                "false".to_string()
            }
        }
        serde_json::Value::Number(n) => n.to_string(),
        serde_json::Value::String(s) => serde_json::to_string(s).unwrap_or_else(|_| "\"\"".into()),
        serde_json::Value::Array(items) => {
            let inner: Vec<String> = items.iter().map(canonical_json).collect();
            format!("[{}]", inner.join(","))
        }
        serde_json::Value::Object(map) => {
            let mut keys: Vec<&String> = map.keys().collect();
            keys.sort();
            let inner: Vec<String> = keys
                .into_iter()
                .map(|k| {
                    let k_json = serde_json::to_string(k).unwrap_or_else(|_| "\"\"".into());
                    format!("{}:{}", k_json, canonical_json(&map[k]))
                })
                .collect();
            format!("{{{}}}", inner.join(","))
        }
    }
}

/// Computes canonical SHA-256 MCP tool digest matching `dev.kira.domain.mcp.ToolDigest.compute`.
pub fn compute_mcp_tool_digest(
    name: &str,
    description: &str,
    input_schema: &serde_json::Value,
    annotations: &serde_json::Value,
) -> String {
    let obj = serde_json::json!({
        "name": name,
        "description": description,
        "inputSchema": input_schema,
        "annotations": annotations,
    });
    let canonical = canonical_json(&obj);
    hex::encode(Sha256::digest(canonical.as_bytes()))
}

fn write_secret_file(path: &Path, data: &[u8]) -> Result<(), std::io::Error> {
    #[cfg(unix)]
    {
        use std::io::Write;
        use std::os::unix::fs::OpenOptionsExt;
        let mut f = std::fs::OpenOptions::new()
            .create(true)
            .truncate(true)
            .write(true)
            .mode(0o600)
            .open(path)?;
        f.write_all(data)?;
        f.sync_all()?;
        Ok(())
    }
    #[cfg(not(unix))]
    {
        std::fs::write(path, data)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn pairing_nonce_single_use_and_expiry() {
        let store = PairingNonceStore::new();
        let entry = store.mint(1_000, PAIRING_NONCE_TTL_SECS);
        assert_eq!(entry.expires_at_secs, 1_300);

        // First claim succeeds.
        assert!(store.consume(&entry.nonce, 1_100).is_ok());
        // Replay fails.
        assert!(matches!(
            store.consume(&entry.nonce, 1_101),
            Err(CryptoError::InvalidPairingNonce)
        ));

        // Expired nonce fails.
        let expired = store.mint(1_000, PAIRING_NONCE_TTL_SECS);
        assert!(matches!(
            store.consume(&expired.nonce, 1_301),
            Err(CryptoError::InvalidPairingNonce)
        ));
    }

    #[test]
    fn xchacha20_vault_roundtrip_and_presence_rejection() {
        let (vault, meta) =
            DaemonVault::init_with_passphrase("node_test", "correct-horse-battery", 8192, 1, 1)
                .expect("init vault");
        let sealed = vault
            .seal_grant("grant_openai", "byok", b"sk-test-secret-123")
            .expect("seal");
        let opened = vault
            .open_grant("grant_openai", "byok", &sealed)
            .expect("open");
        assert_eq!(opened.as_slice(), b"sk-test-secret-123");

        // Wrong grant_id / AAD fails decryption.
        assert!(vault.open_grant("grant_other", "byok", &sealed).is_err());

        // Lock -> unlock with wrong passphrase fails; correct passphrase succeeds.
        vault.lock();
        assert!(!vault.is_unlocked());
        assert!(vault.open_grant("grant_openai", "byok", &sealed).is_err());
        assert!(vault.unlock_with_passphrase(&meta, "wrong").is_err());
        vault
            .unlock_with_passphrase(&meta, "correct-horse-battery")
            .expect("unlock");
        let reopened = vault
            .open_grant("grant_openai", "byok", &sealed)
            .expect("reopen");
        assert_eq!(reopened.as_slice(), b"sk-test-secret-123");

        // K_presence custody is strictly forbidden.
        assert!(matches!(
            vault.seal_grant("k_presence", "byok", b"never"),
            Err(CryptoError::PresenceKeyForbidden)
        ));
        assert!(matches!(
            vault.seal_grant("g1", "K_presence", b"never"),
            Err(CryptoError::PresenceKeyForbidden)
        ));
    }

    #[test]
    fn tls_cert_generates_spki_sha256_and_ed25519_request_replay_rejected() {
        let identity = HostIdentity::from_seed([7u8; 32]);
        let tls = TlsMaterial::generate(&identity.node_id, &["localhost".into(), "127.0.0.1".into()])
            .expect("tls gen");
        assert_eq!(tls.spki_sha256.len(), 64);

        let device_key = SigningKey::from_bytes(&[9u8; 32]);
        let device_pk_hex = hex::encode(device_key.verifying_key().to_bytes());
        let msg = canonical_http_signing_input("POST", "/v1/rpc", 2_000, "nonce-12345678", b"{}");
        let sig_hex = hex::encode(device_key.sign(&msg).to_bytes());
        assert!(verify_ed25519_hex(&device_pk_hex, &msg, &sig_hex).is_ok());

        let guard = RequestReplayGuard::new();
        assert!(guard
            .check_and_record("dev-1", "nonce-12345678", 2_000, 2_005)
            .is_ok());
        assert!(matches!(
            guard.check_and_record("dev-1", "nonce-12345678", 2_000, 2_006),
            Err(CryptoError::ReplayDetected)
        ));
        assert!(matches!(
            guard.check_and_record("dev-1", "nonce-99999999", 1_000, 2_006),
            Err(CryptoError::TimestampSkew)
        ));
    }

    #[test]
    fn tls_load_or_generate_regenerates_only_when_sans_missing_and_allowed() {
        let dir = tempfile::tempdir().unwrap();
        let cert_path = dir.path().join("tls_cert.pem");
        let key_path = dir.path().join("tls_key.pem");
        let initial_sans = vec!["localhost".into(), "127.0.0.1".into()];

        let first = TlsMaterial::load_or_generate(&cert_path, &key_path, "node_abc", &initial_sans, true)
            .expect("initial gen");
        assert!(cert_covers_sans(&first.cert_der, &initial_sans).unwrap());

        // Same SANs -> reuses existing cert unchanged.
        let reused = TlsMaterial::load_or_generate(&cert_path, &key_path, "node_abc", &initial_sans, true)
            .expect("reuse");
        assert_eq!(first.spki_sha256, reused.spki_sha256);

        // Missing public host SAN with allow_regenerate = false -> keeps existing cert.
        let updated_sans = vec!["localhost".into(), "127.0.0.1".into(), "203.0.113.10".into()];
        let kept = TlsMaterial::load_or_generate(&cert_path, &key_path, "node_abc", &updated_sans, false)
            .expect("keep");
        assert_eq!(first.spki_sha256, kept.spki_sha256);
        assert!(!cert_covers_sans(&kept.cert_der, &updated_sans).unwrap());

        // Missing public host SAN with allow_regenerate = true -> regenerates cert covering new SAN.
        let regen = TlsMaterial::load_or_generate(&cert_path, &key_path, "node_abc", &updated_sans, true)
            .expect("regen");
        assert_ne!(first.spki_sha256, regen.spki_sha256);
        assert!(cert_covers_sans(&regen.cert_der, &updated_sans).unwrap());
    }

    #[test]
    fn x25519_shared_secret_rejects_low_order_points() {
        let sk = [0x42u8; 32];
        let zero_point = [0u8; 32];
        let mut one_point = [0u8; 32];
        one_point[0] = 1;

        assert!(matches!(
            x25519_shared_secret(&sk, &zero_point),
            Err(CryptoError::InvalidKey(_))
        ));
        assert!(matches!(
            x25519_shared_secret(&sk, &one_point),
            Err(CryptoError::InvalidKey(_))
        ));

        // Valid X25519 keypair succeeds and matches symmetrically.
        let sk_b = [0x24u8; 32];
        let pk_a = x25519_public_key(&sk);
        let pk_b = x25519_public_key(&sk_b);
        let s1 = x25519_shared_secret(&sk, &pk_b).expect("valid shared secret A->B");
        let s2 = x25519_shared_secret(&sk_b, &pk_a).expect("valid shared secret B->A");
        assert_eq!(s1, s2);
    }
}
