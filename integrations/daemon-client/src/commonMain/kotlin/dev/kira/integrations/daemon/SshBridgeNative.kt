package dev.kira.integrations.daemon

/**
 * Platform entry point for the Rust `kira-ssh-bridge` (`kira_ssh.h`) native transport.
 * Returns [SshTransportPort.Unsupported] cleanly when the native library is not yet packaged,
 * allowing UI onboarding to fall back seamlessly to the 1-line `curl | sh` or Docker setup flow.
 */
expect object PlatformSshTransport {
    fun defaultTransport(): SshTransportPort
}
