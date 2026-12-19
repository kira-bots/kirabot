#ifndef KIRA_SSH_H
#define KIRA_SSH_H

#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

/**
 * Probes an SSH server's host key without authenticating (for explicit user TOFU confirmation).
 *
 * Returns 0 on success and populates `*out_json` with a NUL-terminated JSON object:
 *   {"host":"...","port":22,"algorithm":"ssh-ed25519","sha256Fingerprint":"SHA256:...","publicKeyOpenSsh":"..."}
 * Returns non-zero on failure and populates `*out_err` with a NUL-terminated UTF-8 error message.
 * Caller MUST free any non-NULL `*out_json` / `*out_err` with `kira_ssh_free_string`.
 */
int32_t kira_ssh_probe_hostkey(
    const char *host,
    uint16_t port,
    char **out_json,
    char **out_err
);

/**
 * Executes a remote command over SSH using a TOFU-verified host key fingerprint.
 *
 * `config_json` fields:
 *   {"host":"...","port":22,"username":"...","expectedHostKeySha256":"SHA256:...","password":"...","privateKeyPem":"...","keyPassphrase":"...","timeoutSecs":60}
 * On success returns 0 and populates `*out_json` with:
 *   {"exitCode":0,"stdout":"...","stderr":"..."}
 */
int32_t kira_ssh_exec(
    const char *config_json,
    const char *command,
    char **out_json,
    char **out_err
);

/**
 * Uploads raw bytes safely over an SSH exec channel to `remote_path` with POSIX `mode` (e.g. 0755).
 * Returns 0 on success; non-zero on failure with `*out_err`.
 */
int32_t kira_ssh_upload(
    const char *config_json,
    const uint8_t *data,
    size_t data_len,
    const char *remote_path,
    uint32_t mode,
    char **out_err
);

/**
 * Runs the safe `kira-daemon` provisioning script over SSH (detects OS/arch, init system,
 * Tailscale IP/DNS, installs verified binary + hardened service unit, executes
 * `kira-daemon init --bootstrap-json`), and returns the parsed pairing bundle JSON in `*out_bundle_json`.
 */
int32_t kira_ssh_bootstrap_daemon(
    const char *config_json,
    const char *options_json,
    char **out_bundle_json,
    char **out_err
);

/**
 * Releases any UTF-8 string allocated by `kira_ssh_*` functions. Safe to call with NULL.
 */
void kira_ssh_free_string(char *ptr);

#ifdef __cplusplus
}
#endif

#endif /* KIRA_SSH_H */
