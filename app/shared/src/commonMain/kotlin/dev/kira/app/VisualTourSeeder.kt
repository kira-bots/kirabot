package dev.kira.app

import dev.kira.app.di.KiraRuntime
import dev.kira.core.database.UserMessageInsert
import dev.kira.core.model.ChatId
import dev.kira.core.model.Outcome
import dev.kira.core.model.SpaceId
import dev.kira.domain.orchestrator.KiraAssistant
import dev.kira.domain.orchestrator.KiraRoutine
import dev.kira.domain.orchestrator.RoutineStep
import dev.kira.security.secrets.SecretRef
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

/** How long after seeding the sample workspace its first reminder is due: past the end of any UI job (6 h max). */
internal const val SEEDED_REMINDER_LEAD_MILLIS: Long = 8 * 3_600_000L

/**
 * Seeds and clears realistic multi-screen sample/visual-tour workspace data in the encrypted store
 * for debug and UI-test verification (never exposed in release builds).
 */
internal class VisualTourSeeder(
    private val controller: KiraAppController,
) {
    /**
     * Populates the real encrypted [dev.kira.core.database.KiraStore] with realistic multi-screen workspace data for
     * debug/uiTest visual verification (never exposed in release builds).
     */
    fun seedPopulatedWorkspace(includeVisualTourExtras: Boolean = false, selectSampleChat: Boolean = true) {
        val rt = controller.runtime ?: return
        val sid = controller.conversationSelection.value.spaceId ?: return
        controller.scope.launch {
            val now = rt.clock.nowMillis()
            val existingChats = rt.store.chats.list(sid.value, state = "active", limit = 50)
            val createdSampleChats = existingChats.none { it.title == "KMP Architecture Review" }
            if (createdSampleChats) {
                val archChat = rt.store.chats.create(sid.value, "KMP Architecture Review")
                val u1 = rt.store.messages.insertUserMessage(
                    chatId = archChat.id,
                    clientMsgId = "seed-u1",
                    text = "Can you review how Kira separates NativeCmpKit from feature screens and show a clean wrapper example?",
                )
                val u1Id = when (u1) {
                    is UserMessageInsert.Inserted -> u1.message.id
                    is UserMessageInsert.Duplicate -> u1.message.id
                }
                val attachment = rt.attachmentStore.put(
                    spaceId = sid.value,
                    mimeType = "text/markdown",
                    rawBytes = "# Architecture notes\nKeep the vendor UI APIs in the design system module.".encodeToByteArray(),
                )
                if (attachment is Outcome.Success) {
                    rt.store.messages.attachPart(u1Id, "attachment", "architecture-notes.md", attachment.value.sha256)
                }
                rt.store.messages.transition(u1Id, "sending", "complete")

                val a1 = rt.store.messages.startAssistant(archChat.id, u1Id, null, "seed-a1")
                rt.store.messages.checkpoint(
                    a1.id,
                    0,
                    "text",
                    """
                    ## NativeCmpKit Boundary
                    Kira keeps all NativeCmpKit imports inside `:ui:designsystem` so feature modules stay clean and portable [mem:ADR-020]:
                    - Use **`Modifier.kiraClickable`** for native haptics and press feedback across iOS, Android, and Desktop.
                    - Wrap **`AdaptiveButton`**, **`AdaptiveDropDown`**, and **`AdaptiveBottomSheet`** once inside `KiraControls.kt` [doc:Kira-Architecture-Spec.pdf#p2].

                    | Surface | Framework | Navigation |
                    | --- | --- | --- |
                    | Android | Compose + Material 3 | Slide-over Drawer |
                    | iOS | Compose + NativeCmpKit | Slide-over Drawer |
                    | Desktop | Compose Desktop | Persistent Rail |

                    ```json
                    {
                      "boundary": ":ui:designsystem",
                      "accent": "#165DFC",
                      "surfaces": ["android", "ios", "desktop"]
                    }
                    ```

                    Both light and dark themes share the same **`#165DFC`** cobalt accent while maintaining WCAG AA contrast.
                    """.trimIndent(),
                )
                rt.store.messages.attachPart(
                    a1.id,
                    "reasoning_summary",
                    "Inspected :ui:designsystem wrappers, Space knowledge chunks, and live T3 threads before drafting the architecture summary.",
                )
                val seedRun = rt.store.runs.start(archChat.id, u1Id)
                val tc1 = rt.store.runs.startToolCall(
                    seedRun.id,
                    "knowledge_search",
                    """{"query":"NativeCmpKit boundary","doc":"Kira-Architecture-Spec.pdf"}""",
                    tainted = false,
                )
                rt.store.runs.finishToolCall(tc1.id, sid.value, "succeeded", null, 184L)
                val tc2 = rt.store.runs.startToolCall(
                    seedRun.id,
                    "t3_list_threads",
                    """{"machine":"MacBook Pro M3"}""",
                    tainted = false,
                )
                rt.store.runs.finishToolCall(tc2.id, sid.value, "succeeded", null, 240L)
                rt.store.runs.transition(seedRun.id, "running", "completed")
                rt.store.messages.attachPart(a1.id, "citation", "ADR-020", "ADR-020 · NativeCmpKit")
                rt.store.messages.attachPart(a1.id, "citation", "Kira-Architecture-Spec.pdf#p2", "Kira-Architecture-Spec.pdf · p.2")
                rt.store.messages.transition(a1.id, "streaming", "complete")

                val u2 = rt.store.messages.insertUserMessage(
                    chatId = archChat.id,
                    clientMsgId = "seed-u2",
                    text = "ممتاز! هل تعمل القائمة الجانبية بنفس السلاسة في اتجاه العربية RTL؟",
                    parentId = a1.id,
                )
                val u2Id = when (u2) {
                    is UserMessageInsert.Inserted -> u2.message.id
                    is UserMessageInsert.Duplicate -> u2.message.id
                }
                rt.store.messages.transition(u2Id, "sending", "complete")

                val a2 = rt.store.messages.startAssistant(archChat.id, u2Id, null, "seed-a2")
                rt.store.messages.checkpoint(
                    a2.id,
                    0,
                    "text",
                    "نعم — يتم عكس القائمة الجانبية وأيقونات الاتجاه تلقائياً مع **`LayoutDirection.Rtl`** بسلاسة.",
                )
                rt.store.messages.transition(a2.id, "streaming", "complete")

                val relChat = rt.store.chats.create(sid.value, "Q4 Release Checklist")
                val ru = rt.store.messages.insertUserMessage(relChat.id, "seed-rel-u1", "Draft the pre-release QA checklist for Android, iOS, and Desktop.")
                val ruId = when (ru) {
                    is UserMessageInsert.Inserted -> ru.message.id
                    is UserMessageInsert.Duplicate -> ru.message.id
                }
                rt.store.messages.transition(ruId, "sending", "complete")

                val arChat = rt.store.chats.create(sid.value, "ملاحظات اجتماع التصميم")
                val aru = rt.store.messages.insertUserMessage(arChat.id, "seed-ar-u1", "لخّص أهم ملاحظات مراجعة واجهة المستخدم.")
                val aruId = when (aru) {
                    is UserMessageInsert.Inserted -> aru.message.id
                    is UserMessageInsert.Duplicate -> aru.message.id
                }
                rt.store.messages.transition(aruId, "sending", "complete")
            }
            // Open the sample chat on explicit "Load sample workspace", visual tour, or first-time seeding,
            // while preserving the active conversation across normal app restarts.
            if (selectSampleChat || createdSampleChats) {
                rt.store.chats.list(sid.value, state = "active", limit = 200)
                    .firstOrNull { it.title == "KMP Architecture Review" }
                    ?.let { sample ->
                        controller.conversationSelection.update { current ->
                            if (current.spaceId == sid) KiraAppController.ConversationSelection(sid, ChatId(sample.id)) else current
                        }
                        controller.persistActiveChat(rt, sid, ChatId(sample.id))
                    }
            }

            if (rt.memoryService.listActive(sid).isEmpty()) {
                rt.store.memories.create(
                    spaceId = sid.value,
                    scope = "space",
                    type = "preference",
                    subject = "user",
                    predicate = "response_style",
                    valueText = "Concise answers with runnable Kotlin examples",
                    displayText = "Prefers concise technical answers with runnable Kotlin Multiplatform examples.",
                )
                rt.store.memories.create(
                    spaceId = sid.value,
                    scope = "space",
                    type = "fact",
                    subject = "user",
                    predicate = "workstation",
                    valueText = "macOS 15 + Android Studio + Xcode",
                    displayText = "Primary development workstation runs macOS 15 with Android Studio and Xcode.",
                )
                rt.store.memories.create(
                    spaceId = sid.value,
                    scope = "space",
                    type = "commitment",
                    subject = "user",
                    predicate = "deadline",
                    valueText = "Share Q4 release notes by Friday 5 PM",
                    displayText = "Share the Q4 release summary and screenshots with the team before Friday 5 PM.",
                )
                rt.store.memories.create(
                    spaceId = sid.value,
                    scope = "space",
                    type = "preference",
                    subject = "user",
                    predicate = "language_personal",
                    valueText = "Arabic for personal notes",
                    displayText = "Prefers Arabic summaries for personal notes and reminders.",
                    sensitivity = "sensitive",
                    status = "pending_confirmation",
                )
            }

            if (rt.store.t3.listMachines().isEmpty()) {
                rt.store.t3.addMachine(
                    id = "mac-studio-1",
                    label = "MacBook Pro M3",
                    endpointUrl = "https://mbp-m3.tailnet.ts.net:8443",
                    environmentId = "env-mbp-m3",
                    oauthClientId = "kira-mobile",
                    modeLimit = "supervised",
                    secretRef = SecretRef.t3Machine("mac-studio-1").value,
                    status = "connected",
                )
                rt.store.t3.addMachine(
                    id = "linux-builder-1",
                    label = "Linux Build Box",
                    endpointUrl = "https://builder.tailnet.ts.net:8443",
                    environmentId = "env-linux-1",
                    oauthClientId = "kira-mobile",
                    modeLimit = "read_only",
                    secretRef = SecretRef.t3Machine("linux-builder-1").value,
                    status = "connected",
                )
                rt.store.t3.upsertThread(
                    machineId = "mac-studio-1",
                    threadId = "thr-ui-polish",
                    projectId = "kirabot",
                    title = "Floating cobalt nav bar & NativeCmpKit polish",
                    status = "running",
                    lastPosition = 18L,
                    lastSeenPosition = 12L,
                    itemsJson = """[{"position":18,"role":"assistant","text":"Reviewed the compact navigation and composer on both mobile platforms."}]""",
                )
                rt.store.t3.upsertCheckpoint(
                    machineId = "mac-studio-1",
                    threadId = "thr-ui-polish",
                    upToPosition = 18L,
                    summaryText = "- [pos:18] (assistant): Reviewed the compact navigation and composer on both mobile platforms.",
                    citationsJson = "[18]",
                )
                rt.store.t3.upsertThread(
                    machineId = "linux-builder-1",
                    threadId = "thr-ci-verify",
                    projectId = "kirabot",
                    title = "Cross-platform UI regression suite",
                    status = "completed",
                    lastPosition = 9L,
                    lastSeenPosition = 9L,
                )
            }

            if (rt.store.mcp.listServers().isEmpty()) {
                rt.store.mcp.addServer(
                    id = "mcp-github",
                    label = "GitHub Workspace",
                    transport = "http",
                    endpoint = "https://mcp.github.example/v1",
                    authKind = "oauth",
                    enabled = true,
                )
                rt.store.mcp.upsertTool(
                    serverId = "mcp-github",
                    toolName = "list_pull_requests",
                    description = "Read open pull requests and CI check statuses.",
                    inputSchemaJson = "{}",
                    annotationsJson = "{}",
                    digestSha256 = "sha256:aaa",
                    pinnedDigestSha256 = "sha256:aaa",
                    digestChanged = false,
                    writeLike = false,
                )
                rt.store.mcp.upsertTool(
                    serverId = "mcp-github",
                    toolName = "create_issue",
                    description = "Open a new issue in a repository after your approval.",
                    inputSchemaJson = "{}",
                    annotationsJson = "{}",
                    digestSha256 = "sha256:bbb",
                    pinnedDigestSha256 = "sha256:bbb",
                    digestChanged = false,
                    writeLike = true,
                )
                rt.store.mcp.upsertTool(
                    serverId = "mcp-github",
                    toolName = "delete_branch",
                    description = "Permanently delete a remote git branch.",
                    inputSchemaJson = "{}",
                    annotationsJson = "{}",
                    digestSha256 = "sha256:ccc",
                    pinnedDigestSha256 = "sha256:ccc",
                    digestChanged = false,
                    writeLike = true,
                )
                rt.store.mcp.setPolicy(sid.value, "mcp-github", "list_pull_requests", "allow")
                rt.store.mcp.setPolicy(sid.value, "mcp-github", "create_issue", "ask")
                rt.store.mcp.setPolicy(sid.value, "mcp-github", "delete_branch", "deny")
                rt.store.mcp.addServer(
                    id = "mcp-legacy-docs",
                    label = "Legacy Docs MCP",
                    transport = "http",
                    endpoint = "https://docs.legacy.example/mcp",
                    authKind = "header",
                    enabled = false,
                )
                rt.store.mcp.setQuarantined("mcp-legacy-docs", true)
            }

            if (rt.assistants.listAssistants().isEmpty()) {
                rt.assistants.upsertAssistant(
                    KiraAssistant(
                        id = "",
                        handle = "coder",
                        name = "Staff KMP Engineer",
                        systemPrompt = "Review Kotlin Multiplatform diffs, enforce clean module boundaries, and suggest crisp fixes.",
                    ),
                )
                rt.assistants.upsertAssistant(
                    KiraAssistant(
                        id = "",
                        handle = "researcher",
                        name = "Deep Analyst",
                        systemPrompt = "Synthesize Space PDFs, web docs, and T3 workspace logs with explicit citations.",
                    ),
                )
            }
            if (rt.assistants.listRoutines().isEmpty()) {
                rt.assistants.upsertRoutine(
                    KiraRoutine(
                        id = "",
                        name = "Morning Brief",
                        steps = listOf(
                            RoutineStep("s1", "Gather context", "Summarize today's reminders and active T3 threads."),
                            RoutineStep("s2", "Action plan", "Turn {{prev}} into 3 prioritized next actions."),
                        ),
                    ),
                )
                rt.assistants.upsertRoutine(
                    KiraRoutine(
                        id = "",
                        name = "Release Audit",
                        steps = listOf(
                            RoutineStep("s1", "Check diffs", "Inspect open changes across Android and iOS targets."),
                            RoutineStep("s2", "Release notes", "Draft concise user-facing highlights from {{prev}}."),
                        ),
                    ),
                )
            }
            if (rt.store.notes.listNotes(sid.value).isEmpty()) {
                val qaNote = rt.store.notes.createNote(
                    spaceId = sid.value,
                    title = "Release QA Checklist",
                    body = "Verify Dark & Light themes, RTL layout, offline queue recovery, and Linux darwinkit iOS run.",
                )
                rt.store.notes.addChecklistItem(sid.value, qaNote.id, "Android KVM 20-flow regression green")
                rt.store.notes.addChecklistItem(sid.value, qaNote.id, "iOS x86sim darwinkit visual tour verified")
            }
            if (!rt.knowledgeIndex.hasDocuments(sid)) {
                rt.knowledgeIndex.indexDocument(
                    spaceId = sid,
                    docId = "seed-doc-arch",
                    title = "Kira-Architecture-Spec.pdf",
                    pages = listOf(
                        1 to "Page 1: Kira uses an encrypted local-first SQLCipher store, EffectBroker HITL approval gates, and a single EgressBroker choke point.",
                        2 to "Page 2: NativeCmpKit wrappers live exclusively in :ui:designsystem while feature screens expose semantic testTags and WCAG AA contrast.",
                    ),
                )
            }
            if (rt.store.effects.inState("succeeded").none { it.space_id == sid.value }) {
                val expiresAt = now + 86_400_000L
                rt.store.write {
                    val settled = rt.store.effects.propose(
                        spaceId = sid.value,
                        runId = null,
                        kind = "t3.launch",
                        target = "MacBook Pro M3 · kirabot",
                        ceoJson = """{"tool":"t3_launch","expires_at":$expiresAt,"taint":false,"args":{"machine":"mac-studio-1","prompt":"Run UI polish"}}""",
                        ceoHash = "seed-settled-hash-1",
                    )
                    rt.store.effects.transition(settled.id, "proposed", "awaiting_approval")
                    val approvalId = rt.store.effects.recordDecision(settled.id, approved = true)
                    rt.store.effects.transition(settled.id, "awaiting_approval", "approved")
                    rt.store.effects.beginDispatch(settled.id, approvalId)
                    rt.store.effects.transition(settled.id, "dispatching", "succeeded")
                }
            }
            if (includeVisualTourExtras) {
                if (rt.store.effects.inState("awaiting_approval").none { it.space_id == sid.value }) {
                    val expiresAt = now + 86_400_000L
                    val pending = rt.store.effects.propose(
                        spaceId = sid.value,
                        runId = null,
                        kind = "webhook.call",
                        target = "https://hooks.kira.internal/release-notify",
                        ceoJson = """{"tool":"webhook_call","expires_at":$expiresAt,"taint":false,"args":{"url":"https://hooks.kira.internal/release-notify","method":"POST","body":"{\"release\":\"v1.0-rc2\"}"}}""",
                        ceoHash = "seed-pending-approval-1",
                    )
                    rt.store.effects.transition(pending.id, "proposed", "awaiting_approval")
                }
                if (rt.store.usage.listBudgets().none { it.account_id == null && it.period_kind == "monthly" }) {
                    rt.store.usage.createBudget(
                        accountId = null,
                        periodKind = "monthly",
                        limitMicros = 25_000_000L,
                        warnPercent = 80,
                        blockOnExceed = true,
                    )
                }
                if (rt.usageService.aggregateSince(now - 30L * 86_400_000L).totalCalls == 0) {
                    rt.store.usage.record(
                        spaceId = sid.value,
                        chatId = null,
                        runId = null,
                        accountId = "seed-openai",
                        routeId = "seed-gpt41",
                        modelId = "gpt-4.1-mini",
                        tokensIn = 118_400L,
                        tokensCached = 42_000L,
                        tokensCacheWrite = 0L,
                        tokensOut = 24_400L,
                        audioInSeconds = 0.0,
                        audioOutSeconds = 0.0,
                        costMicros = 4_820_000L,
                        estimated = false,
                        priceVersion = "seed",
                    )
                }
            }

            if (rt.store.notifications.listReminders(sid.value).isEmpty()) {
                val tz = TimeZone.currentSystemDefault()
                // Due well after any UI job ends (GitHub stops a job at 6 h). A seeded reminder due in 45 minutes fired as a
                // real notification in the middle of the full iOS replay (47540113713): its banner covered the next
                // flow's tap target and the tap opened the Inbox instead.
                val due1 = now + SEEDED_REMINDER_LEAD_MILLIS
                val due2 = now + SEEDED_REMINDER_LEAD_MILLIS + 2 * 3_600_000L
                @OptIn(ExperimentalTime::class)
                val iso1 = Instant.fromEpochMilliseconds(due1).toLocalDateTime(tz).toString().take(16).replace('T', ' ')
                @OptIn(ExperimentalTime::class)
                val iso2 = Instant.fromEpochMilliseconds(due2).toLocalDateTime(tz).toString().take(16).replace('T', ' ')
                rt.store.notifications.createReminder(sid.value, "Review Android & Desktop screenshots", "", due1, tz.id, iso1)
                rt.store.notifications.createReminder(sid.value, "Sync with design on v1.0 ship list", "", due2, tz.id, iso2)
            }

            rt.store.notifications.postInboxItem(
                spaceId = sid.value,
                kind = "t3_milestone",
                title = "Cross-platform UI review ready",
                body = "The latest app screenshots are ready for review.",
                dedupeKey = "seed:t3:passed:${sid.value}",
                priority = "normal",
            )
            rt.store.notifications.postInboxItem(
                spaceId = sid.value,
                kind = "reminder_due",
                title = "Release notes due before 5 PM",
                body = "Draft is ready in Q4 Release Checklist.",
                dedupeKey = "seed:rem:release:${sid.value}",
                priority = "high",
            )

            rt.store.settings.put("ui.sample_workspace", "1")
            controller._ui.update { prev ->
                prev.copy(
                    voice = prev.voice.copy(
                        captionsText = "You: Summarize what changed in the Kira mobile shell.\n\nKira: Chat is now the primary canvas with a clean slide-over drawer, inline tool work logs, rich Markdown tables, HITL approval cards, and full Arabic RTL mirroring.",
                    ),
                )
            }
            controller.refreshAll()
        }
    }

    /** Removes all sample workspace items created by [seedPopulatedWorkspace] without touching user API keys or real chats. */
    fun clearSampleWorkspace() {
        val rt = controller.runtime ?: return
        controller.scope.launch {
            val sid = controller.conversationSelection.value.spaceId ?: return@launch
            val sampleChatTitles = setOf("KMP Architecture Review", "Q4 Release Checklist", "ملاحظات اجتماع التصميم")
            rt.store.chats.list(sid.value, state = "active", limit = 200)
                .filter { it.title in sampleChatTitles }
                .forEach { chat ->
                    rt.store.chats.trash(chat.id)
                    rt.store.chats.deleteTrashedNow(chat.id)
                }

            val sampleMemoryTexts = setOf(
                "Prefers concise technical answers with runnable Kotlin Multiplatform examples.",
                "Primary development workstation runs macOS 15 with Android Studio and Xcode.",
                "Share the Q4 release summary and screenshots with the team before Friday 5 PM.",
                "Prefers Arabic summaries for personal notes and reminders.",
            )
            (rt.memoryService.listActive(sid) + rt.memoryService.listPendingConfirmation(sid))
                .filter { it.displayText in sampleMemoryTexts }
                .forEach { mem -> rt.memoryService.forget(mem.id) }

            listOf("mac-studio-1", "linux-builder-1").forEach { mid ->
                runCatching { rt.store.t3.removeMachine(mid) }
            }
            listOf("mcp-github", "mcp-legacy-docs").forEach { mcpId ->
                runCatching { rt.mcpService.removeServer(mcpId) }
            }
            runCatching { rt.mcpService.syncToolsInto(rt.toolRegistry) }

            val sampleAssistants = setOf("coder" to "Staff KMP Engineer", "researcher" to "Deep Analyst")
            rt.assistants.listAssistants()
                .filter { (it.handle to it.name) in sampleAssistants }
                .forEach { rt.assistants.deleteAssistant(it.id) }

            val sampleRoutines = setOf("Morning Brief", "Release Audit")
            rt.assistants.listRoutines()
                .filter { it.name in sampleRoutines }
                .forEach { rt.assistants.deleteRoutine(it.id) }

            rt.store.notes.listNotes(sid.value)
                .filter { it.title == "Release QA Checklist" }
                .forEach { rt.store.notes.deleteNote(it.id) }

            val sampleReminders = setOf("Review Android & Desktop screenshots", "Sync with design on v1.0 ship list")
            rt.store.notifications.listReminders(sid.value)
                .filter { it.title in sampleReminders }
                .forEach { rt.reminderService.markDone(it.id) }

            val sampleInbox = setOf("Cross-platform UI review ready", "Release notes due before 5 PM")
            rt.store.notifications.listActiveInbox()
                .filter { it.title in sampleInbox }
                .forEach { rt.store.notifications.dismissInboxItem(it.id) }

            rt.store.settings.delete("ui.sample_workspace")

            val nextChat = rt.store.chats.ensureHomeChat(sid.value)
            controller.conversationSelection.value = KiraAppController.ConversationSelection(sid, ChatId(nextChat.id))
            controller.persistActiveChat(rt, sid, ChatId(nextChat.id))

            controller._ui.update { prev ->
                val clearCaptions = prev.voice.captionsText.startsWith("You: Summarize what changed in the Kira mobile shell.")
                prev.copy(
                    hasSampleWorkspace = false,
                    voice = if (clearCaptions) prev.voice.copy(captionsText = "") else prev.voice,
                )
            }
            controller.refreshAll()
        }
    }

    fun hasSampleWorkspace(rt: KiraRuntime, sid: SpaceId): Boolean =
        rt.store.settings.get("ui.sample_workspace") == "1" ||
            rt.store.chats.list(sid.value, state = "active", limit = 200).any { it.title == "KMP Architecture Review" } ||
            rt.store.t3.listMachines().any { it.id == "mac-studio-1" }
}
