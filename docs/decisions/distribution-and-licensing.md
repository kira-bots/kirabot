# ADR-009: Distribution channels, licensing and store obligations (proposed)

Status: **proposed. These are planning assumptions, not a licensing decision.** Added by the [full-plan reconciliation](../planning/reviews/full-plan-reconciliation.md) (FPO-05, NEON-AUD-08) on 2026-11-23. Owner: Sol (coordination), with Neon (stores), Opus 5.5 (security and processors) and Astra (product surfaces). No licence has been chosen, no store account opened, no legal review done and no external party contacted. Every row below needs owner sign-off before a release artifact is built.

## Context

Kira has no central service ([ADR-001](foundations.md#adr-001-placement-and-project-authority)). Stores still impose obligations on the publisher of an artifact. Some of these need a publisher-reachable endpoint. The plan must say which obligations exist, which channel they bind, and how to meet them without adding identity, telemetry or a core-network dependency.

## Decision (planning assumptions)

1. **Source licence.** Assume Apache-2.0 for Kira's own code, so third-party notices and patent terms are simple to propagate. Assets keep their own licences ([native dependencies](../platforms/native-dependencies-and-notices.md)). The project name and icon are not licensed with the code. A self-builder ships under another name unless authorized.
2. **Channels.**

| Channel | Signed by | Push and notifications | Publisher surfaces | Store obligations |
| --- | --- | --- | --- | --- |
| Store builds (Google Play, Apple App Store, and Microsoft Store where selected) | Publisher | Local notifications in the baseline. APNs and FCM need publisher sender credentials. [Delivery proof](../implementation-tasks/foundation.md#p0-proof-gates-full-probes-not-executed) | Play AI-content report intake in item 3 | Apply the obligations of the selected store only. |
| Self-build from source | The user | The user's own UnifiedPush distributor where supported. The self-builder can configure their own APNs or FCM credentials. | None | None from Kira. The build shows "self-built, not publisher-signed". |
| Direct distribution of a publisher-signed APK, notarized Developer ID macOS app, or signed Windows installer | Publisher | Local notifications in the baseline | No required report intake | Applicable platform signing, license, and distribution obligations. Store-specific checks apply only to store artifacts. |

3. **In-app AI-content report path (Google Play).** Google Play's [AI-generated content policy](https://support.google.com/googleplay/android-developer/answer/13985936) (read 2026-11-23 in the [Opus audit](../planning/reviews/full-plan-opus.md#23-public-evidence-fetched-unauthenticated-read-only)) requires apps that generate content with AI to let users report or flag offensive content to the developer **without leaving the app**. An OS share sheet or an email intent leaves the app, so it does not satisfy the requirement on its own.

| Property | Rule |
| --- | --- |
| Entry | A "Report this response" action on every model-generated message, attachment summary and voice caption |
| Drafting | Offline. The draft is stored in the project journal as `rpt_` with state `draft`. |
| Redaction | Show reason, app version, and an optionally included, redacted excerpt in the exact payload preview. Remove credentials, project records, account IDs, and private processor settings. When source data has disclosure restrictions, send a reason-only report and omit the affected content. |
| Transmission | Only on an explicit tap of "Send report". It goes through the egress broker to a single publisher intake host declared in the build and listed under Settings → Privacy as a destination. That host is in the broker allowlist only for the Play flavour and only for `report.send`. There is no automatic send, no retry after the user leaves the screen, and no batching with any other traffic. |
| Separation | The consented, Play-specific intake is independent of identity, telemetry, and core use. An unreachable intake leaves the standalone assistant available. |
| Receipt | Journal dispatch before sending. Record `sent` with the report ID only after acknowledgement. Record `not_sent` only with affirmative pre-send evidence. A timeout or lost receipt after upload remains `outcome_unknown`. Preserve the draft and avoid automatic retransmission in either case. |
| Gate | For the Play flavor, document content safeguards per enabled generation route, name the report retention and review owner, and recheck the AI-generated content policy before submitting. Only that artifact depends on the report intake and Play checks. |

Apple App Store requirements for generated content are re-verified at the same gate. The flow above is built once and enabled per flavour.

4. **Store declarations (owner: Neon, with Opus for processor lists).**

| Item | Planning assumption | Gate |
| --- | --- | --- |
| Apple privacy manifest (`PrivacyInfo.xcprivacy`) | Declare the required-reason APIs actually used (for example file timestamps, disk space and user defaults) and include manifests from third-party SDKs | Generated from the build and diffed in CI |
| App Store privacy labels | Declare each data type the app transmits off device, including to user-configured providers, with purpose "App functionality". Declare the report intake separately. "Data not collected" is claimed only for flavours where it is true. | Owner review per release |
| Play Data safety | Same data inventory. Declare encryption in transit. Declare the deletion path ([lifecycle](../features/lifecycle-settings-and-diagnostics.md)). | Owner review per release |
| Processor disclosure scope | Conservative: every destination class the user can configure is listed in-app with its processor and retention fields from the [provider registry](../providers/registry.md). Store labels follow the stricter reading where the guidance is ambiguous. | Re-verify the store guidance at T-P1-NEON-04 |
| Encryption export status | The app uses standard algorithms (AES-GCM, ChaCha20-Poly1305, TLS 1.3, P-256, Argon2id) through bundled libraries. Assume mass-market classification applies. The publisher records the determination and any self-classification or reporting duty before the first store upload. Apple's `ITSAppUsesNonExemptEncryption` follows that determination. | Not verified. Blocks the first store upload. |
| SBOM and notices | CycloneDX or SPDX SBOM per artifact (T-P1-SEC-06). In-app notices generated from it. | AT-LIC-01 |
| Self-build push | Documented build-time switches for UnifiedPush and for the builder's own APNs or FCM project. Never a Kira-held credential. | Documentation only |
| Sign in with ChatGPT eligibility | Plan usage stays free of any Kira charge or paywall ([ADR-006](provider-and-context.md)). The Neon audit reports that commercial or paid distribution needs issuer approval; this is re-verified against the current terms before any channel enables SIWC. | Blocks SIWC per channel, not the app |

## Alternatives

| Option | Verdict |
| --- | --- |
| GPL-3.0 or AGPL for Kira code | Not chosen as the planning assumption. It conflicts with store terms for some channels, and it does not protect the no-telemetry property better than code review does. Can be revisited by the owner. |
| No Play distribution, so no intake | Viable fallback. If no intake owner is found, Kira ships on Play-free Android channels only (side-load, F-Droid-style self-build). |
| Reports by email or share sheet only | Rejected for Play. They leave the app. They remain an extra option. |
| A publisher account and telemetry service | Rejected. It violates the standalone and no-telemetry goals. |

## Consequences

- One small publisher surface exists for Play builds only. It is optional for everything else.
- Store declarations become per-release artifacts with owners.
- The licence row is still open. Changing it later changes notices, not architecture.

## Falsifiers and review triggers

Revisit if store policy changes the report requirement, if a store rejects the redacted payload, if the export determination requires more than a record, or if the owner selects a different licence.

## Acceptance

| ID | Scenario | Pass |
| --- | --- | --- |
| AT-STORE-01 | Draft offline, reopen after process death, test both pre-send failure and a lost reply after upload, and inspect payloads with restricted-content canaries. Exercise reporting and app review safeguards on the Play flavor and launch a direct build without the intake. | The draft survives. Egress requires explicit send. Only a verified pre-send failure yields `not_sent`, while an uncertain receipt remains `outcome_unknown` with zero automatic replay. The payload matches the consent preview and contains zero restricted canaries. The core works with the intake blocked. |

Tasks: [T-P1-NEON-04](../implementation-tasks/edge.md#4-phase-p1-standalone-mvp-edge-tasks) and T-P0-SCOPE-05.

## Production-phasing amendment (2026-11-28)

ADR-009 remains **proposed**. The R1 plan relies on it for the Play AI-content report intake (risk [K-R07](../production-plan/missing-features-and-risks.md#3-risk-register-phase-1)). It also adds a static domain that serves only App Link and Universal Link association files, the signed model catalog and the signed release manifest, and that processes no user data ([ADR-017](production-phasing.md#adr-017-t3-code-is-the-r1-external-agent-integration-read-and-control), [ADR-021](production-phasing.md#adr-021-github-actions-only-build-qualification-and-release)). ADR-009 should be accepted, or revised, before the Play production listing.
