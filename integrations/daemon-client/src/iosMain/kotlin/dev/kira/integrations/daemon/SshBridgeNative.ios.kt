package dev.kira.integrations.daemon

/**
 * iOS `cinterop` hook for `libkira_ssh_bridge.a` (`daemon/kira-ssh-bridge/include/kira_ssh.h`).
 * The iOS shell binds its `cinterop` adapter into [nativeBridge] at launch; until bound, falls back
 * cleanly to [SshTransportPort.Unsupported] without blocking Linux-only cross-compilation.
 */
object IosSshBridgeHook {
    var nativeBridge: SshTransportPort? = null
}

actual object PlatformSshTransport {
    actual fun defaultTransport(): SshTransportPort =
        IosSshBridgeHook.nativeBridge ?: SshTransportPort.Unsupported
}
