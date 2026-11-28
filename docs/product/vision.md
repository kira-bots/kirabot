# Kira Bot product vision

Kira is a personal assistant that people run on their own devices. Someone can keep a work project, notes, prompts, conversations, model choices and credentials under their control, then choose whether a particular task may use a remote provider, connector or their own always-on machine. Opening a project, inspecting saved work, configuring an agent and managing local records must work without a Kira account. Generating a local answer requires compatible locally available weights and adequate device resources. Product and distribution gates determine the supported model/device combinations.

A useful first session begins with a local project and a choice of available inference routes. The UI shows where text, images or audio will go and who will pay. A user can ask a question, inspect the records used, save a correction, and later delete it. The user can create another agent from a preset and grant it read access to a specific connector account. A request to send a message shows the target and content before dispatch. A user who wants work to continue after closing a phone can choose an eligible user-operated executor and inspect its access, cost and availability.

People working across projects need predictable memory boundaries. People using voice need a visible recording state, accessible interruption and a way to review consequential actions on screen. People delegating work need to know which device owns each job, what happened, which results are partial, and whether an action’s outcome is unknown. These experiences take precedence over the number of model or connector logos.

## Proposed release outcomes

| Horizon | Experience to demonstrate | Evidence needed |
| --- | --- | --- |
| P0 proof | An offline local interaction on a declared reference device; a streamed remote tool proposal; simulated loss of an external write receipt | Reproducible offline/network observations, account-scoped adapter fixtures, and durable recovery outcomes |
| P1 MVP | Create a local project and profile, hold text conversations, select records, connect an optional provider, approve an explicitly supported action, inspect jobs | Cross-platform floor and accessibility tests; local custody, revocation and restore checks |
| P2 Core | Named user-host execution, scoped connectors, multimodal attachment and voice choices, recurring jobs, configurable notifications | OS-specific lifecycle results, tested connector scopes, voice consent and metering |
| P3 Advanced | Multiple agents, composable workflows, cross-device operation, coding companions and additional integrations | Reconciliation with uncertain outcomes, pairing and workflow cancellation evidence |
| P4 Long-term | Federated agent exchange, shareable template collections and proactive opt-in assistance | User demand, interoperability, trust, revocation and resource evidence |

Success measures are candidates for evaluation. Can someone identify which provider received a record, predict what an agent can change, withdraw access and distinguish a completed action from an uncertain one? Compare first-task completion, correct disclosure predictions, duplicate external effects, interruption recovery, accessibility and cost estimate accuracy across declared platform tiers. Numeric release thresholds await representative devices, languages and user research. The [feature catalog](feature-catalog.md) owns requirement IDs and maturity; the [planning status](../planning-status.md) owns decision gates.
