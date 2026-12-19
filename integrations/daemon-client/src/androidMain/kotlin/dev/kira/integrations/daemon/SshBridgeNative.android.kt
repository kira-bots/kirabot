package dev.kira.integrations.daemon

/**
 * Android hook for `libkira_ssh_bridge.so` (built from `daemon/kira-ssh-bridge` via `cargo-ndk` / `cargo-zigbuild`).
 * Host Android builds register a JNI bridge into [nativeBridge] when the `.so` is packaged; otherwise falls back
 * gracefully to [SshTransportPort.Unsupported] so the 1-line `curl | sh` & Docker flows stay available.
 */
object AndroidSshBridgeHook {
    @Volatile
    var nativeBridge: SshTransportPort? = null
}

actual object PlatformSshTransport {
    actual fun defaultTransport(): SshTransportPort =
        AndroidSshBridgeHook.nativeBridge ?: SshTransportPort.Unsupported
}
