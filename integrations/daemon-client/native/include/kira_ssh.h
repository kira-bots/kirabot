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
 * Generates a fresh Ed25519 OpenSSH client keypair in memory.
 * On success returns 0 and populates `*out_json` with:
 *   {"privateKeyPem":"...","publicKeyOpenSsh":"ssh-ed25519 ...","sha256Fingerprint":"SHA256:..."}
 */
int32_t kira_ssh_generate_ed25519_keypair(
    const char *comment,
    char **out_json,
    char **out_err
);

/**
 * Starts a local loopback TCP -> SSH `direct-tcpip` tunnel to `remote_host:remote_port`
 * over a TOFU-verified SSH session.
 * On success returns 0 and populates `*out_json` with:
 *   {"tunnelId":"tun_...","localHost":"127.0.0.1","localPort":12345}
 */
int32_t kira_ssh_tunnel_start(
    const char *config_json,
    const char *remote_host,
    uint16_t remote_port,
    char **out_json,
    char **out_err
);

/**
 * Returns 1 if `tunnel_id` is currently active and connected, 0 otherwise.
 */
int32_t kira_ssh_tunnel_status(const char *tunnel_id);

/**
 * Stops and removes an active SSH tunnel created by `kira_ssh_tunnel_start`.
 */
int32_t kira_ssh_tunnel_stop(const char *tunnel_id);

/**
 * Releases any UTF-8 string allocated by `kira_ssh_*` functions. Safe to call with NULL.
 */
void kira_ssh_free_string(char *ptr);

#ifdef __cplusplus
}
#endif

#endif /* KIRA_SSH_H */
