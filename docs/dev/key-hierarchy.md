# Key hierarchy (R1)

Owner: Opus 5.5 (core, authority, crypto, brokers). Date: 2026-11-28 (Africa/Cairo). Status: implemented for T-R1-SEC-01, with platform evidence linked from the [implementation status](../production-plan/implementation-status.md).

This page describes the keys that exist in R1 and where each one lives. It implements [architecture §5.2](../production-plan/phase-1-architecture.md#52-keys) and ADR-014.

## Keys

| Key | Size | Created | Stored in | Protects |
| --- | --- | --- | --- | --- |
| Platform wrapping key | AES-256 (Android) or platform-managed | First `put` on Android; the OS manages it on Apple, Windows and Linux | Android Keystore (StrongBox if present, otherwise TEE); Apple Keychain; DPAPI user key; Secret Service collection key | Every `SecretStore` item |
| Store key (`store/key-v1`) | 256 bits from the platform CSPRNG | First run, by `StoreKeyProvider` | `SecretStore` item | The SQLCipher database (raw-key PRAGMA, no KDF per open) |
| Attachment keys | 256 bits | Per blob, HKDF from the store key (T-R1-DATA-02 and later) | Not stored; derived | Content-addressed attachment files |
| Credentials (`provider/…`, `t3/…`, `mcp/…`) | Opaque bytes | When the user adds an account, machine or server | `SecretStore` items; only the `secret_ref` string is in the database | Provider API keys, OAuth tokens, T3 pairing and MCP credentials |
| Backup key | Argon2id from the user's passphrase | Per export (T-R1-DATA-04) | Not stored | The `kira-backup-v1` archive |

A copied database file reveals no credentials, because credentials are never in it, and it cannot be opened without the store key, which never leaves the platform secret service.

## Platform implementations (`platform/keystore`)

| Platform | Class | Storage | Notes |
| --- | --- | --- | --- |
| Android | `AndroidKeystoreSecretStore` | One file per secret in `noBackupFilesDir/kira-secrets`, sealed with AES-256-GCM under a non-exportable Keystore key | The secret's reference is GCM associated data, so moving a file under another name fails authentication. `KeyPermanentlyInvalidatedException` maps to `INVALIDATED`. The StrongBox request falls back to the TEE when the device has no StrongBox. |
| iOS | `KeychainSecretStore` | Generic-password items, service `dev.kira.secrets`, account = reference | `kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly`, `kSecAttrSynchronizable = false`. Access control requiring user presence is added with app lock (T-R1-SEC-02). |
| macOS | `MacKeychainSecretStore` (JVM, JNA to Security.framework) | Generic-password items as on iOS | Unsigned development runs use the login keychain. A signed build with a keychain access group passes `useDataProtectionKeychain = true`. |
| Windows (CI-only in R1) | `WindowsDpapiSecretStore` | One file per secret, DPAPI user scope | The reference is DPAPI entropy. |
| Linux (CI-only in R1) | `LinuxSecretServiceSecretStore` | libsecret items with schema `dev.kira.Secret` | Values are base64 because the libsecret password API is string-based. A missing daemon maps to `UNAVAILABLE`. |

## Store-key lifecycle (`StoreKeyProvider`, `core/database`)

1. If the key exists, check its size and use it. A wrong size is `CORRUPTED`.
2. If no key exists but the database file does, the result is `Lost`. The app must not create a new key over an existing store. It offers restore from backup (T-R1-DATA-04) or an explicit reset.
3. If neither exists, generate 32 random bytes, store them, read them back and compare, then zero the temporary buffers.

Keystore invalidation surfaces as `SecretStoreException(INVALIDATED)`. The UI shows "Secrets need re-entry", and the store key is recovered from a backup.

## Failure kinds

| Kind | Meaning | User-facing handling |
| --- | --- | --- |
| `UNAVAILABLE` | No secret service (locked before first unlock, no keyring daemon) | Retry after unlock; on desktop Linux, explain the missing service |
| `INVALIDATED` | The wrapping key is gone (for example biometric re-enrollment) | Re-entry flow; store key from backup |
| `CORRUPTED` | Authentication or decoding failed | Treated as missing for credentials (re-entry); for the store key, the restore flow |
| `PLATFORM` | Any other OS status, included in the message | Diagnostics export |

## Not yet covered

- The 50 ms unwrap target is a hypothesis until it is measured on the reference phone (T-R1-QA).
- No physical-device runs yet. StrongBox behavior in particular needs a device with StrongBox.
