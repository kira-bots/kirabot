# Requirement traceability

One row per [catalog requirement](../product/feature-catalog.md). Decisions are in [foundation ADRs](../decisions/foundations.md), [ADR-006](../decisions/provider-and-context.md) and [ADR-007/008](../decisions/voice-and-connectors.md). Task IDs refer to actual [foundation](../implementation-tasks/foundation.md), [product](../implementation-tasks/product.md) and [edge](../implementation-tasks/edge.md) tasks. The [dependency graph](../implementation-tasks/dependency-graph.md) defines ordering. These links describe future work and specified acceptance tests, without asserting a pass.

| Requirement | Feature specification | Decision | Future task(s) | Acceptance evidence to collect |
| --- | --- | --- | --- | --- |
| R-RUNTIME-01 | [F-RUNTIME](../runtime-agents/agent-lifecycle.md), [F-PLACEMENT](../architecture/system.md) | ADR-001/002/003 | T-P0-PLAT-01, T-P0-PROD-02, T-P0-SEC-05, T-P1-RT-04, T-P1-PROD-07 | AT-PLACE-01, AT-PLACE-02, AT-EGRESS-01, AT-API-01, AT-API-04, AT-EGRESS-02, AT-LIFE-03 |
| R-RUNTIME-02 | [F-PLACEMENT](../architecture/system.md) | ADR-001/005 | T-P2-HOST-01, T-P2-HOST-04, T-P2-EFF-06 (remote-holder path), T-P1-DATA-07, T-P2-SEC-10, T-P2-HOST-05, T-P2-NEON-09 | AT-PLACE-03, AT-PLACE-04, AT-PLACE-07, AT-API-08, AT-SEC-14, [AT-HOST-01](../platforms/support-matrix.md#9-acceptance-criteria-at-plat--at-host-01), AT-PLACE-05, AT-PLACE-08, AT-API-01, AT-API-04, AT-PERF-HOST-01 |
| R-IDENTITY-01 | [F-IDENTITY](../security/trust-and-permissions.md) | ADR-005 | T-P1-SEC-01, T-P1-SEC-03, T-P2-HOST-02, T-P1-SEC-09, T-P1-PROD-07 | AT-SEC-07, AT-SEC-10, AT-API-05, AT-SEC-15, AT-SEC-16, AT-SEC-17, AT-LIFE-02 |
| R-DATA-01 | [F-DATA](../architecture/authority-and-data.md) | ADR-004/005 | T-P1-DATA-01, T-P1-DATA-05, T-P1-DATA-07, T-P1-PROD-07 | AT-DATA-02, AT-DATA-05, AT-SEC-02, AT-SEC-11, AT-DATA-07, AT-DATA-01, AT-DATA-03, AT-DATA-09, AT-DATA-10, AT-PLACE-05, AT-LIFE-01 |
| R-DATA-02 | [F-SYNC](../architecture/authority-and-data.md) | ADR-001/004 | T-P3-SYNC-01, T-P3-SYNC-02 | AT-SYNC-01, AT-SYNC-02, AT-CORE-FAULT-02, AT-DATA-08 |
| R-PROVIDER-01 | [F-PROVIDER](../providers/registry.md) | ADR-006 | T-P1-PROD-01, T-P1-PROD-02, T-P1-RT-04 | AT-ROUTE-01, AT-SIWC-01, AT-EGRESS-01 |
| R-PROVIDER-02 | [F-PROVIDER](../providers/registry.md) | ADR-006 | T-P0-PROD-01, T-P1-PROD-01, T-P1-EFF-03, T-P1-DATA-07 | AT-ROUTE-01, AT-COST-01, AT-COST-02 |
| R-AGENT-01 | [F-RUNTIME](../runtime-agents/agent-lifecycle.md) | ADR-003/005/006 | T-P1-PROD-03 | AT-PROFILE-01, AT-SEC-04 |
| R-AGENT-02 | [F-RUNTIME](../runtime-agents/agent-lifecycle.md) | ADR-001/003/004 | T-P3-PROD-01, T-P3-RT-03 | AT-DELEGATE-01, AT-COST-01, AT-CORE-FAULT-01 |
| R-AGENT-03 | [F-A2A](../runtime-agents/agent-lifecycle.md) | ADR-003/005/006 | T-P4-PROD-01, T-P4-A2A-01 | AT-A2A-01 |
| R-CHAT-01 | [F-CHAT](../features/conversations-and-memory.md) | ADR-003/004/006 | T-P1-PROD-04 | AT-CHAT-01, AT-API-02 |
| R-CHAT-02 | [F-MEDIA](../features/voice-and-media.md), [chat](../features/conversations-and-memory.md) | ADR-006/007 | T-P1-PROD-04, T-P2-PROD-03, T-P1-NEON-03, T-P2-NEON-04 | AT-CHAT-02, AT-MEDIA-01, AT-MEDIA-02, AT-EGRESS-02 |
| R-MEMORY-01 | [F-MEMORY](../features/conversations-and-memory.md) | ADR-004/006 | T-P1-PROD-05, T-P2-PROD-01, T-P2-DATA-08 | AT-MEMORY-01, AT-DATA-04, AT-PRIVACY-01 |
| R-MEMORY-02 | [F-MEMORY](../features/conversations-and-memory.md) | ADR-004/006 | T-P1-PROD-05, T-P1-DATA-04 | AT-MEMORY-02, AT-MEMORY-03, AT-PRIVACY-01 |
| R-VOICE-01 | [F-VOICE](../features/voice-and-media.md) | ADR-006/007 | T-P2-PROD-03, T-P2-NEON-02, T-P2-NEON-03, T-P3-NEON-01 | AT-VOICE-FAULT-01, AT-API-06, AT-VOICE-01, AT-VOICE-02, AT-VOICE-03, AT-VOICE-05, AT-EGRESS-02 |
| R-VOICE-02 | [F-PLATFORM](../platforms/support-matrix.md) | ADR-002/007 | T-P1-NEON-01, T-P2-NEON-02 | AT-VOICE-FAULT-01, AT-VOICE-04, AT-PLAT-06, AT-DEVICE-04 |
| R-TOOLS-01 | [F-TOOLS](../security/trust-and-permissions.md) | ADR-004/005/008 | T-P1-EFF-01, T-P1-PROD-05, T-P1-PROD-06, T-P2-EFF-06 (remote-holder path), T-P1-SEC-09, T-P1-PROD-08 | AT-LOCAL-NOTE-01, AT-SEC-03, AT-SEC-04, AT-SEC-05, AT-CORE-FAULT-01, AT-SEC-12, AT-SEC-13, AT-API-08, AT-SEC-06, AT-SEC-09, AT-SEC-17, AT-UX-01 |
| R-CONNECT-01 | [F-CONNECT](../integrations/connector-system.md), [profiles](../integrations/service-profiles.md) | ADR-005/008 | T-P1-NEON-02, T-P2-NEON-05, T-P2-NEON-06, T-P2-NEON-07, T-P2-NEON-08 | AT-CONNECT-01, AT-CONNECT-02, AT-CONNECT-03, AT-CONNECT-04, AT-CONNECT-05, AT-API-07, AT-API-09, AT-SEC-06 |
| R-CONNECT-02 | [F-CONNECT](../integrations/connector-system.md), [profiles](../integrations/service-profiles.md) | ADR-005/008 | T-P2-NEON-06, T-P3-NEON-02, T-P4-NEON-01 | AT-CONNECT-01, AT-CONNECT-02, AT-CONNECT-03, AT-CONNECT-04, AT-CONNECT-05, AT-CONNECT-06, AT-PROACT-03 |
| R-DEVICE-01 | [F-DEVICE](../features/device-and-proactivity.md) | ADR-001/005/008 | T-P1-NEON-01, T-P3-NEON-03 | AT-CONNECT-01, AT-PLACE-04, AT-DEVICE-01, AT-DEVICE-02, AT-DEVICE-03, AT-DEVICE-05 |
| R-DEVICE-02 | [F-PLATFORM](../platforms/support-matrix.md) | ADR-002/005/008 | T-P1-NEON-01, T-P3-NEON-03 | AT-SEC-05, AT-DEVICE-04 |
| R-JOBS-01 | [F-JOBS](../features/tasks-and-notifications.md), [data](../architecture/authority-and-data.md) | ADR-001/004 | T-P1-PROD-06, T-P2-PROD-02, T-P2-DATA-06 | AT-JOBS-01, AT-DATA-06, AT-PLACE-06 |
| R-JOBS-02 | [F-JOBS](../features/tasks-and-notifications.md) | ADR-001/004/005 | T-P1-PROD-06, T-P2-EFF-06 (remote-holder path) | AT-JOBS-02, AT-JOBS-03, AT-API-03, AT-API-08 |
| R-JOBS-03 | [F-PLATFORM](../platforms/support-matrix.md), [jobs](../features/tasks-and-notifications.md) | ADR-001/002 | T-P0-PLAT-03, T-P2-PROD-02, T-P2-NEON-01, T-P3-NEON-04 | AT-JOBS-04, AT-PROACT-01, AT-PLAT-02 |
| R-JOBS-04 | [F-JOBS](../architecture/authority-and-data.md#101-event-triggers-and-trigger-occurrence-identity), [F-DEVICE](../features/device-and-proactivity.md) | ADR-004/008 | T-P2-NEON-08, T-P3-NEON-02, T-P3-NEON-04 | AT-PROACT-03 |
| R-NOTIFY-01 | [F-NOTIFY](../features/tasks-and-notifications.md) | ADR-001/004/005 | T-P2-PROD-02, T-P2-NEON-01, T-P3-NEON-04, T-P4-NEON-01, T-P3-DELIV-01 | AT-NOTIFY-01, AT-NOTIFY-FAULT-01, AT-SEC-08, AT-PROACT-02, AT-PLAT-05 |
| R-NOTIFY-02 | [F-NOTIFY](../features/tasks-and-notifications.md) | ADR-005 | T-P1-PROD-06 | AT-NOTIFY-02, AT-SEC-08, AT-PROACT-02 |
| R-PLATFORM-01 | [F-PLATFORM](../platforms/support-matrix.md), [placement](../architecture/system.md) | ADR-002 | T-P0-PLAT-01, T-P0-PLAT-04, T-P0-NEON-01, T-P0-NEON-02, T-P1-NEON-01, T-P2-NEON-01, T-P0-SCOPE-05, T-P1-NEON-04, T-P2-NEON-09 | AT-PLACE-01, AT-PLACE-02, AT-PLAT-01, AT-PLAT-02, AT-PLAT-03, AT-PLAT-04, AT-PLAT-05, AT-PLAT-06, AT-STORE-01, AT-LIC-01, AT-HOST-01 |
| R-AUDIT-01 | [F-AUDIT](../security/trust-and-permissions.md) | ADR-004/005/006 | T-P1-SEC-05, T-P1-PROD-06, T-P1-PROD-07 | AT-SEC-01, AT-SEC-02, AT-COST-01, AT-AUDIT-01, AT-DIAG-01, AT-STORE-01 |
| R-DISCOVERY-01 | [F-DISCOVERY](../runtime-agents/agent-lifecycle.md) | ADR-005/006 | T-P4-PROD-02 | AT-DISCOVERY-01 |

Acceptance specifications reside in the linked feature docs plus [control API](../api-specifications/control-plane.md), [security](../security/trust-and-permissions.md), [presence](../security/presence-and-intent-authorization.md), [native transport](../security/native-transport-egress.md), [data](../architecture/authority-and-data.md), [node state](../architecture/node-state-and-recovery.md), [native dependencies](../platforms/native-dependencies-and-notices.md), [ADR-009](../decisions/distribution-and-licensing.md), [lifecycle](../features/lifecycle-settings-and-diagnostics.md) and [cross-system testing](strategy.md). Every AT defined in those documents appears in at least one row above (checked by the reconciliation's set comparison). Target-specific acceptance fixtures live in the linked platform, media, device and connector specifications.

## R1 production mapping (2026-11-28)

The table above is the original mapping, kept as history. The table below maps **all 45 catalog requirements** (30 original plus 15 added by [ADR-010](../decisions/production-phasing.md#adr-010-production-first-releases-replace-p0p4-as-delivery-units)) to their production release, the R1 tasks in the [R1 task graph](../production-plan/phase-1-task-graph.md), and the acceptance IDs. The new acceptance IDs are defined in the [R1 acceptance catalog](../production-plan/phase-1-product-spec.md#12-acceptance-catalog-r1). "Original row" means that deferred work keeps the original tasks and acceptance evidence from the table above.

| Requirement | Release | Decision | R1 task(s) | R1 acceptance evidence |
| --- | --- | --- | --- | --- |
| R-RUNTIME-01 | R1 partial, R4 full | ADR-011/012/019 | T-R1-PROV-05, T-R1-SEC-03, T-R1-CORE-03 | AT-PROV-03, AT-EGRESS-01, AT-SEC-19 (R4: AT-PLACE-01/02) |
| R-RUNTIME-02 | R2 | ADR-011 | Deferred (original T-P2-HOST-*) | Original row |
| R-IDENTITY-01 | R1 local, R2 pairing | ADR-014 | T-R1-SEC-01, T-R1-SEC-02, T-R1-DATA-04 | AT-SEC-18, AT-BACKUP-02 |
| R-DATA-01 | R1 | ADR-014 | T-R1-DATA-04, T-R1-CORE-04 | AT-BACKUP-01, AT-BACKUP-02, AT-DATA-02, AT-DATA-05 |
| R-DATA-02 | R2, R3 | ADR-011/014 | Deferred (original T-P3-SYNC-*) | Original row |
| R-PROVIDER-01 | R1 | ADR-019 | T-R1-PROV-01, T-R1-PROV-02, T-R1-PROV-03, T-R1-PROV-04, T-R1-PROV-05, T-R1-PROV-06 | AT-PROV-01, AT-PROV-02, AT-PROV-03, AT-PROV-04, AT-ROUTE-01, AT-CHAT-07 |
| R-PROVIDER-02 | R1 | ADR-019 | T-R1-PROV-01, T-R1-PROV-07 | AT-PROV-05, AT-COST-01, AT-COST-02 |
| R-AGENT-01 | R1 lite, R3 full | ADR-010 | T-R1-CORE-04 | AT-CHAT-09 (R3: AT-PROFILE-01) |
| R-AGENT-02 | R3 | ADR-010 | Deferred | Original row |
| R-AGENT-03 | R4 | ADR-010 | Deferred | Original row |
| R-CHAT-01 | R1 | ADR-013/014 | T-R1-CORE-03, T-R1-CORE-04, T-R1-UI-04, T-R1-UI-05 | AT-CHAT-01, AT-CHAT-03, AT-CHAT-04, AT-CHAT-05, AT-CHAT-06, AT-CHAT-07 |
| R-CHAT-02 | R1 | ADR-014/016 | T-R1-CORE-02, T-R1-CORE-05, T-R1-UI-04 | AT-CHAT-02, AT-CHAT-08 |
| R-MEMORY-01 | R1 | ADR-015 | T-R1-MEM-01, T-R1-MEM-03, T-R1-UI-06 | AT-MEMORY-01, AT-AMEM-05, AT-AMEM-06 |
| R-MEMORY-02 | R1 | ADR-015 | T-R1-MEM-01, T-R1-UI-06 | AT-MEMORY-02, AT-MEMORY-03, AT-AMEM-02, AT-AMEM-05 |
| R-MEMORY-03 | R1 | ADR-015 | T-R1-MEM-02 | AT-AMEM-01, AT-AMEM-02 |
| R-MEMORY-04 | R1 | ADR-015 | T-R1-MEM-02, T-R1-UI-06 | AT-AMEM-03 |
| R-MEMORY-05 | R1 | ADR-015 | T-R1-MEM-03, T-R1-MEM-04, T-R1-TOOL-01 | AT-AMEM-04, AT-AMEM-06 |
| R-VOICE-01 | R1 | ADR-016 | T-R1-VOICE-01, T-R1-VOICE-02, T-R1-VOICE-04, T-R1-UI-08, T-R1-QA-03 | AT-LIVE-01, AT-LIVE-02, AT-LIVE-03, AT-LIVE-04, AT-LIVE-05, AT-LIVE-06 |
| R-VOICE-02 | Exclusion | ADR-016 | T-R1-VOICE-02 (foreground-only capture, product spec L-12) | Original row |
| R-VOICE-03 | R1 | ADR-016 | T-R1-VOICE-03, T-R1-UI-08 | AT-VMSG-01, AT-VMSG-02, AT-VMSG-03 |
| R-TOOLS-01 | R1 | ADR-013/017/018 | T-R1-SEC-04, T-R1-ORCH-01, T-R1-TOOL-01, T-R1-TOOL-02, T-R1-TOOL-03, T-R1-MCP-02, T-R1-T3-05, T-R1-SEC-05 | AT-ORCH-03, AT-ORCH-04, AT-MCP-02, AT-T3-04, AT-SEC-20 |
| R-CONNECT-01 | R2 | ADR-008 | Deferred | Original row |
| R-CONNECT-02 | R3 | ADR-008 | Deferred | Original row |
| R-DEVICE-01 | R3 | ADR-008 | Deferred | Original row |
| R-DEVICE-02 | Exclusion | ADR-008 | None | Original row |
| R-JOBS-01 | R1 one-off, R2 recurrence | ADR-011 | T-R1-NOTIF-02, T-R1-UI-10 | AT-REMIND-02, AT-REMIND-04 |
| R-JOBS-02 | R1 | ADR-013/017 | T-R1-SEC-04, T-R1-CORE-03, T-R1-T3-05 | AT-CHAT-04, AT-T3-04, AT-T3-05 |
| R-JOBS-03 | Exclusion | ADR-011 | T-R1-NOTIF-03 (limits documented) | Original row |
| R-JOBS-04 | R3 | ADR-010 | Deferred | Original row |
| R-NOTIFY-01 | R1 local, R2 push, R3 UnifiedPush | ADR-011 | T-R1-NOTIF-01, T-R1-NOTIF-02, T-R1-T3-06, T-R1-UI-10 | AT-REMIND-01, AT-REMIND-03, AT-T3-06 |
| R-NOTIFY-02 | R1 | ADR-011 | T-R1-NOTIF-01, T-R1-UI-03 | AT-NOTIFY-02 |
| R-PLATFORM-01 | R1 Tier A distributed, R2 Tier B | ADR-020/021 | T-R1-PLAT-02, T-R1-UI-12, T-R1-CI-02, T-R1-REL-02 | AT-UI-01, AT-UI-02, AT-UI-03, AT-UI-04, AT-CI-02, AT-REL-03 |
| R-AUDIT-01 | R1 | ADR-013/014 | T-R1-CORE-06, T-R1-PROV-07, T-R1-SEC-03 | AT-DIAG-02, AT-PROV-05, AT-SEC-19 |
| R-DISCOVERY-01 | R4 | ADR-010 | Deferred | Original row |
| R-T3-01 | R1 | ADR-017 | T-R1-T3-01, T-R1-T3-02, T-R1-UI-07 | AT-T3-01, AT-T3-02, AT-T3-07 |
| R-T3-02 | R1 | ADR-017 | T-R1-T3-03, T-R1-T3-04 | AT-T3-03, AT-T3-09 |
| R-T3-03 | R1 | ADR-017 | T-R1-T3-05, T-R1-T3-06, T-R1-QA-02 | AT-T3-04, AT-T3-05, AT-T3-06, AT-T3-08 |
| R-ORCH-01 | R1 | ADR-013 | T-R1-ORCH-01, T-R1-ORCH-02 | AT-ORCH-01, AT-ORCH-02, AT-ORCH-03, AT-ORCH-04, AT-ORCH-05, AT-ORCH-06 |
| R-TOKEN-01 | R1 | ADR-015 | T-R1-MEM-03, T-R1-QA-01 | AT-TOK-01, AT-TOK-02, AT-TOK-03, AT-TOK-04, AT-TOK-05 |
| R-MCP-01 | R1 | ADR-018 | T-R1-MCP-01, T-R1-MCP-02, T-R1-UI-09 | AT-MCP-01, AT-MCP-02, AT-MCP-03, AT-MCP-04 |
| R-REMIND-01 | R1 | ADR-011 | T-R1-NOTIF-01, T-R1-NOTIF-02 | AT-REMIND-01, AT-REMIND-02, AT-REMIND-03, AT-REMIND-04 |
| R-UI-01 | R1 | ADR-020 | T-R1-UI-01, T-R1-UI-02, T-R1-UI-03, T-R1-UI-12 | AT-UI-01, AT-UI-02, AT-UI-03, AT-UI-04 |
| R-CI-01 | R1 | ADR-021 | T-R1-CI-01, T-R1-CI-02, T-R1-CI-03, T-R1-CI-04 | AT-CI-01, AT-CI-02, AT-CI-03, AT-CI-04 |
| R-REL-01 | R1 | ADR-009/021 | T-R1-CI-04, T-R1-REL-01, T-R1-REL-02, T-R1-REL-03 | AT-REL-01, AT-REL-02, AT-REL-03, AT-REL-04, AT-STORE-01 |
| R-ONBOARD-01 | R1 | ADR-019/020 | T-R1-UI-11, T-R1-PROV-06 | AT-ONBOARD-01 |
