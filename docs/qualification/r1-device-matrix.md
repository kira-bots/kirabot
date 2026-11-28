# Kira Bot R1 — Physical-Device Qualification Matrix (T-R1-REL-02)

Automated CI covers unit, contract, security red-team, desktop, Android emulator, and iOS simulator tests. The rows below require **physical Tier A hardware** and MUST be executed and signed off by the owner before public store promotion (never marked complete from emulator/simulator runs):

| Acceptance ID | Procedure | Android Phone | iPhone (iOS) | macOS (Apple Silicon) | Status |
| --- | --- | --- | --- | --- | --- |
| AT-LIVE-01 / 02 | Speakerphone & Bluetooth live voice latency (`<= 1.2 s`) and AEC barge-in (`<= 50 ms`) | Pending HW | Pending HW | Pending HW | Awaiting physical devices |
| AT-VMSG-03 | Background voice recording & OS interruption (incoming phone call) | Pending HW | Pending HW | n/a | Awaiting physical devices |
| AT-REMIND-01 | Killed-app exact-alarm / local notification delivery across sleep/Doze | Pending HW | Pending HW | Pending HW | Awaiting physical devices |
| AT-T3-01 | Mobile Universal Link / App Link OAuth pairing against live T3 over Tailscale HTTPS | Pending HW | Pending HW | Pending HW | Awaiting physical devices |
| AT-SEC-18 | Hardware biometric prompt (Face ID / Touch ID / StrongBox BiometricPrompt) | Pending HW | Pending HW | Pending HW | Awaiting physical devices |
| AT-REL-03 | Closed beta upload & install (Play Internal / TestFlight / Notarized DMG) | Pending Store | Pending Store | Pending Notarization | Awaiting owner release accounts |
