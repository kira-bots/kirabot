package dev.kira.domain.t3

import dev.kira.core.common.KiraClock
import dev.kira.core.database.JvmEncryptedDriverFactory
import dev.kira.core.database.KiraStoreOpener
import dev.kira.core.database.StoreKeyProvider
import dev.kira.core.database.StoreOpenResult
import dev.kira.core.model.ChatId
import dev.kira.core.model.EffectState
import dev.kira.core.model.KiraError
import dev.kira.core.model.Outcome
import dev.kira.core.model.RunId
import dev.kira.core.model.SpaceId
import dev.kira.security.net.DestinationPolicy
import dev.kira.core.testing.InMemorySecretStore
import dev.kira.domain.orchestrator.ToolContext
import dev.kira.domain.orchestrator.ToolOutcome
import dev.kira.domain.orchestrator.ToolRegistry
import dev.kira.domain.tools.effects.EffectBroker
import dev.kira.domain.tools.effects.EffectRequest
import dev.kira.domain.tools.effects.Proposal
import dev.kira.domain.tools.effects.ReconcileResult
import dev.kira.domain.tools.effects.TaintTracker
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** T3 identity verification, truncation resync, cited delta summary, effect reconciliation, monitoring & wipe (T-R1-T3-02..06). */
class T3ServicesTest {
    @Test fun fullT3LifecycleIdentityMismatchResyncSummaryReconcileAndWipe() = runTest {
        val dir = Files.createTempDirectory("kira-t3-test").toFile()
        val secrets = InMemorySecretStore()
        val opener = KiraStoreOpener(JvmEncryptedDriverFactory(dir), StoreKeyProvider(secrets), "0.1.0-test")
        val store = (opener.open() as StoreOpenResult.Opened).store
        try {
            var reportedEnvId = "env-mac-1"
            var dropSendResponse = false
            var launchError: KiraError? = null
            var launchCalls = 0
            var lastSelection: T3ModelSelection? = null
            val sentClientIds = mutableListOf<String>()
            var threadListCalls = 0
            val transport = object : T3TransportPort {
                override suspend fun readEnvironment(target: T3MachineTarget) =
                    Outcome.Success(T3EnvironmentInfo(reportedEnvId, "Mac Studio", "0.1.13"))
                override suspend fun listProjects(target: T3MachineTarget) =
                    Outcome.Success(listOf(T3ProjectDto("p1", "kirabot", "/code/kirabot")))
                override suspend fun listThreads(target: T3MachineTarget): Outcome<List<T3ThreadDto>> {
                    threadListCalls++
                    return Outcome.Success(
                        listOf(
                            T3ThreadDto(
                                threadId = "t1",
                                projectId = "p1",
                                title = "Fix CI",
                                status = "running",
                                lastPosition = 2,
                                activeRunId = "run-9",
                                items = listOf(
                                    T3ThreadItem(1, "user", "Run compile check"),
                                    T3ThreadItem(2, "assistant", "Compile check passed"),
                                ),
                            ),
                        ),
                    )
                }
                override suspend fun readThread(target: T3MachineTarget, threadId: String, afterPosition: Long) =
                    Outcome.Success(
                        T3ThreadDto(
                            threadId = threadId,
                            projectId = "p1",
                            title = "Fix CI",
                            status = "running",
                            lastPosition = 3,
                            activeRunId = "run-9",
                            items = listOf(
                                T3ThreadItem(1, "user", "Run compile check"),
                                T3ThreadItem(2, "assistant", "Compile check passed"),
                                T3ThreadItem(3, "user", "Now run tests", clientRequestId = sentClientIds.lastOrNull()),
                            ),
                            runStatus = "running",
                            runStatuses = mapOf("run-9" to "running", "run-8" to "interrupted"),
                        ),
                    )
                override suspend fun pollEvents(target: T3MachineTarget, cursor: String?) =
                    Outcome.Success(
                        T3PollResult(
                            nextCursor = "cur-2",
                            truncated = cursor == null,
                            events = listOf(
                                T3MilestoneEvent("ev-1", "t1", "needs_input", "Approve PR merge?", 3, 1000L),
                            ),
                        ),
                    )
                override suspend fun launchThread(target: T3MachineTarget, projectId: String?, title: String, message: String, runtimeMode: String, clientRequestId: String, modelSelection: T3ModelSelection?): Outcome<T3ThreadDto> {
                    launchCalls++
                    lastSelection = modelSelection
                    return launchError?.let { Outcome.Failure(it) } ?: Outcome.Success(T3ThreadDto("t2", projectId, title, "running", 1))
                }
                override suspend fun listModels(target: T3MachineTarget) = Outcome.Success(
                    T3ModelCatalog(
                        inheritedProviderInstanceId = null,
                        inheritedModel = null,
                        providers = listOf(T3ProviderModels("codex", "codex", "Codex", listOf(T3ModelDto("gpt-5.3-codex", "GPT-5.3 Codex")))),
                    ),
                )
                override suspend fun sendMessage(target: T3MachineTarget, threadId: String, message: String, mode: String, clientRequestId: String): Outcome<String> {
                    sentClientIds += clientRequestId
                    return if (dropSendResponse) Outcome.Failure(KiraError.Network("dropped after apply"))
                    else Outcome.Success("run-10")
                }
                override suspend fun interruptRun(target: T3MachineTarget, threadId: String, runId: String, stop: Boolean, clientRequestId: String) =
                    Outcome.Success(Unit)
            }

            val policy = DestinationPolicy()
            val machines = MachineService(store, secrets, transport, policy)
            val spaceId = SpaceId(store.spaces.list().first().id)

            // Full access without explicit confirmation is refused
            assertIs<Outcome.Failure>(
                machines.pairMachine("Mac", "https://mac.ts.net/mcp", "env-mac-1", "cid-1", "tok-1", T3ModeLimit.FULL_ACCESS, confirmFullAccess = false),
            )
            val machine = assertIs<Outcome.Success<dev.kira.core.database.db.T3_machine>>(
                machines.pairMachine("Mac", "https://mac.ts.net/mcp", "env-mac-1", "cid-1", "tok-1"),
            ).value
            assertEquals(T3ConnectionStatus.CONNECTED, assertIs<Outcome.Success<T3ConnectionStatus>>(machines.checkHealth(machine.id)).value)

            // Spoofed environmentId triggers IDENTITY_MISMATCH and immediately revokes egress allowlist (Issue #26)
            reportedEnvId = "env-evil-99"
            assertEquals(T3ConnectionStatus.IDENTITY_MISMATCH, assertIs<Outcome.Success<T3ConnectionStatus>>(machines.checkHealth(machine.id)).value)
            assertTrue(policy.destinations.value.none { dev.kira.security.net.EgressPurpose.T3 in it.purposes }, "IDENTITY_MISMATCH must revoke egress allowlist immediately")
            reportedEnvId = "env-mac-1"
            assertEquals(T3ConnectionStatus.CONNECTED, assertIs<Outcome.Success<T3ConnectionStatus>>(machines.checkHealth(machine.id)).value)
            assertTrue(policy.destinations.value.any { dev.kira.security.net.EgressPurpose.T3 in it.purposes })

            // Monitor + poll truncation triggers full resync + deduplicated high-priority inbox item
            val projection = T3Projection(store, machines, transport)
            val monitor = T3Monitor(store, projection, KiraClock.System)
            monitor.watch(machine.id, "t1", spaceId)
            assertEquals(1, monitor.pollWatchedMachines())
            assertEquals(1, threadListCalls) // truncated=true triggered refreshMachine
            // Second poll with same eventId must dedupe to 0 new inbox items
            assertEquals(0, monitor.pollWatchedMachines())
            assertEquals("high", store.notifications.listActiveInbox().single().priority)

            // Incremental cited delta summary
            val summarizer = T3Summarizer(store, projection)
            val delta = summarizer.summarizeChanges(machine.id, "t1")
            assertEquals(listOf(1L, 2L), delta.citations)
            assertTrue(delta.citedBullets.all { "[pos:" in it })
            assertTrue("Mac" in summarizer.statusTableMarkdown())

            // EffectBroker + T3EffectAdapter + crash-during-dispatch -> outcome_unknown -> reconcile -> reconciled_succeeded
            val adapter = T3EffectAdapter(machines, transport)
            val broker = EffectBroker(store, KiraClock.System, TaintTracker(store), reconcilers = listOf(adapter))
            val proposal = assertIs<Outcome.Success<Proposal>>(
                broker.propose(
                    EffectRequest(
                        spaceId = spaceId,
                        runId = null,
                        kind = T3EffectAdapter.KIND_SEND,
                        tool = "t3_send",
                        target = "${machine.id}/t1",
                        args = buildJsonObject {
                            put("machine_id", machine.id)
                            put("thread_id", "t1")
                            put("message", "Now run tests")
                        },
                    ),
                ),
            ).value
            assertIs<Proposal.NeedsApproval>(proposal)
            assertIs<Outcome.Success<*>>(broker.approvalSheet.approve(proposal.effect.id))
            dropSendResponse = true
            val dispatched = assertIs<Outcome.Success<dev.kira.core.model.Effect>>(broker.dispatch(proposal.effect.id, adapter)).value
            assertEquals(EffectState.OUTCOME_UNKNOWN, dispatched.state)
            val reconciled = broker.reconcileUnknown()
            assertEquals(ReconcileResult.SUCCEEDED, reconciled[proposal.effect.id])
            assertEquals(EffectState.RECONCILED_SUCCEEDED.wire, store.effects.get(proposal.effect.id.value)!!.state)

            // Launch reconciliation must NEVER match an unrelated thread by title alone (Issue #15)
            val launchProp = assertIs<Outcome.Success<Proposal>>(
                broker.propose(
                    EffectRequest(
                        spaceId = spaceId,
                        runId = null,
                        kind = T3EffectAdapter.KIND_LAUNCH,
                        tool = "t3_launch",
                        target = "${machine.id}/Fix CI",
                        args = buildJsonObject {
                            put("machine_id", machine.id)
                            put("title", "Fix CI") // matches existing unrelated thread t1's title!
                            put("message", "Start fresh")
                        },
                    ),
                ),
            ).value
            assertEquals(ReconcileResult.UNKNOWN, adapter.reconcile(launchProp.effect))

            // An interrupt reconciles against the run it named, not whichever run is newest: run-8 was interrupted
            // while run-9 (the active run) is still running.
            suspend fun interruptOf(runId: String) = assertIs<Outcome.Success<Proposal>>(
                broker.propose(
                    EffectRequest(
                        spaceId = spaceId,
                        runId = null,
                        kind = T3EffectAdapter.KIND_INTERRUPT,
                        tool = "t3_interrupt",
                        target = "${machine.id}/t1",
                        args = buildJsonObject {
                            put("machine_id", machine.id)
                            put("thread_id", "t1")
                            put("run_id", runId)
                        },
                    ),
                ),
            ).value.effect
            assertEquals(ReconcileResult.SUCCEEDED, adapter.reconcile(interruptOf("run-8")))
            assertEquals(ReconcileResult.UNKNOWN, adapter.reconcile(interruptOf("run-9")), "the active run is still running")

            // T3's own refusal code proves nothing ran, so the launch is FAILED, never OUTCOME_UNKNOWN (#60).
            // A transport error after send still leaves it unknown.
            suspend fun launch(title: String, extra: Map<String, String> = emptyMap()): dev.kira.core.model.Effect {
                val p = assertIs<Outcome.Success<Proposal>>(
                    broker.propose(
                        EffectRequest(
                            spaceId = spaceId,
                            runId = null,
                            kind = T3EffectAdapter.KIND_LAUNCH,
                            tool = "t3_launch",
                            target = "${machine.id}/$title",
                            args = buildJsonObject {
                                put("machine_id", machine.id)
                                put("title", title)
                                put("message", "Go")
                                extra.forEach { (k, v) -> put(k, v) }
                            },
                        ),
                    ),
                ).value
                assertIs<Outcome.Success<*>>(broker.approvalSheet.approve(p.effect.id))
                return p.effect
            }
            launchError = KiraError.InvalidRequest("""{"_tag":"OrchestratorMcpFailure","code":"invalid_request"}""")
            val refused = launch("Refused launch")
            assertEquals(EffectState.FAILED, assertIs<Outcome.Success<dev.kira.core.model.Effect>>(broker.dispatch(refused.id, adapter)).value.state)
            launchError = KiraError.ProviderUnavailable("MCP HTTP 502")
            val unclear = launch("Unclear launch")
            assertEquals(EffectState.OUTCOME_UNKNOWN, assertIs<Outcome.Success<dev.kira.core.model.Effect>>(broker.dispatch(unclear.id, adapter)).value.state)
            launchError = null

            // A launch on a chosen model sends T3's modelSelection. Half a selection is refused before T3 is called (#60).
            val chosen = launch("Chosen model", mapOf("provider_instance_id" to "codex", "model" to "gpt-5.3-codex"))
            assertEquals(EffectState.SUCCEEDED, assertIs<Outcome.Success<dev.kira.core.model.Effect>>(broker.dispatch(chosen.id, adapter)).value.state)
            assertEquals(T3ModelSelection("codex", "gpt-5.3-codex"), lastSelection)
            val callsBeforeHalf = launchCalls
            val half = launch("Half a selection", mapOf("model" to "gpt-5.3-codex"))
            assertEquals(EffectState.FAILED, assertIs<Outcome.Success<dev.kira.core.model.Effect>>(broker.dispatch(half.id, adapter)).value.state)
            assertEquals(callsBeforeHalf, launchCalls, "T3 is never called with half a selection")

            // The assistant finds the models with t3_models and names the chosen one in the approval summary.
            val registry = ToolRegistry()
            registerT3Tools(registry, summarizer, projection, machines, transport)
            val ctx = ToolContext(spaceId, ChatId("c1"), RunId("r1"), isTainted = false)
            val models = assertIs<ToolOutcome.Result>(registry.get("t3_models")!!.invoke(ctx, buildJsonObject { put("machine_id", machine.id) }))
            assertTrue("No default model" in models.displayText && "GPT-5.3 Codex" in models.displayText, models.displayText)
            assertTrue(models.tainted, "model names come from the machine")
            val proposed = assertIs<ToolOutcome.ProposedEffect>(
                registry.get("t3_launch")!!.invoke(
                    ctx,
                    buildJsonObject {
                        put("machine_id", machine.id)
                        put("title", "Add tests")
                        put("message", "Go")
                        put("provider_instance_id", "codex")
                        put("model", "gpt-5.3-codex")
                    },
                ),
            )
            assertTrue("gpt-5.3-codex (codex)" in proposed.displaySummary, proposed.displaySummary)
            assertIs<ToolOutcome.Error>(
                registry.get("t3_launch")!!.invoke(
                    ctx,
                    buildJsonObject {
                        put("machine_id", machine.id)
                        put("title", "Add tests")
                        put("message", "Go")
                        put("provider_instance_id", "codex")
                    },
                ),
            )

            // With the monitor, a thread Kira launches is watched so its milestones reach the Inbox. A machine with no
            // milestone cursor gets one before the launch: T3 starts a cursorless poll from "now", so a run that settled
            // before Kira's first poll would otherwise be missed.
            val watching = T3EffectAdapter(machines, transport, monitor)
            store.t3.updateCursor(machine.id, null)
            val watched = launch("Watched launch")
            assertEquals(EffectState.SUCCEEDED, assertIs<Outcome.Success<dev.kira.core.model.Effect>>(broker.dispatch(watched.id, watching)).value.state)
            assertEquals("cur-2", store.t3.getMachine(machine.id)?.event_cursor, "the cursor is taken before the launch")
            assertTrue(monitor.hasWatches())
            assertTrue(store.t3.listWatches().any { it.thread_id == "t2" && it.space_id == spaceId.value }, "the launched thread is watched in its space")

            // Removing machine wipes token AND all cached threads/checkpoints/watches (AT-T3-07)
            machines.removeMachine(machine.id)
            assertNull(secrets.get(dev.kira.security.secrets.SecretRef("t3/${machine.id}")))
            assertTrue(store.t3.listThreads(machine.id).isEmpty())
            assertTrue(store.t3.listWatches().isEmpty())

            val legacyId = "sample-machine"
            store.t3.addMachine(
                id = legacyId,
                label = "Sample machine",
                endpointUrl = "https://sample.example.test",
                environmentId = "sample-env",
                oauthClientId = "kira-test",
                modeLimit = "read_only",
                secretRef = "t3:$legacyId",
                status = "connected",
            )
            val canonicalRef = dev.kira.security.secrets.SecretRef.t3Machine(legacyId)
            secrets.put(canonicalRef, byteArrayOf(1))
            machines.removeMachine(legacyId)
            assertNull(store.t3.getMachine(legacyId))
            assertNull(secrets.get(canonicalRef))
        } finally {
            store.close()
            dir.deleteRecursively()
        }
    }

    /**
     * Issue #133: the monitor polled machines one after another with no deadline, so a machine that accepted the
     * request and never answered held every other machine. Now the stalled poll times out and the next machine's
     * milestone still reaches the Inbox, on this tick and the next.
     */
    @Test fun aStalledMachineDoesNotHoldBackTheOthers() = runTest {
        val dir = Files.createTempDirectory("kira-t3-stall").toFile()
        val secrets = InMemorySecretStore()
        val store = (KiraStoreOpener(JvmEncryptedDriverFactory(dir), StoreKeyProvider(secrets), "0.1.0-test").open() as StoreOpenResult.Opened).store
        try {
            val envByUrl = mapOf("https://stuck.ts.net/mcp" to "env-stuck", "https://ok.ts.net/mcp" to "env-ok")
            var stalledPolls = 0
            var okPolls = 0
            val transport = object : T3TransportPort {
                override suspend fun readEnvironment(target: T3MachineTarget) =
                    Outcome.Success(T3EnvironmentInfo(envByUrl.getValue(target.endpointUrl), "Mac", "0.1.13"))
                override suspend fun listProjects(target: T3MachineTarget) = Outcome.Success(emptyList<T3ProjectDto>())
                override suspend fun listThreads(target: T3MachineTarget) = Outcome.Success(emptyList<T3ThreadDto>())
                override suspend fun readThread(target: T3MachineTarget, threadId: String, afterPosition: Long) =
                    Outcome.Failure(KiraError.InvalidRequest("unused"))
                override suspend fun pollEvents(target: T3MachineTarget, cursor: String?): Outcome<T3PollResult> {
                    if (target.endpointUrl == "https://stuck.ts.net/mcp") {
                        stalledPolls++
                        awaitCancellation()
                    }
                    okPolls++
                    return Outcome.Success(
                        T3PollResult("cur-$okPolls", truncated = false, events = listOf(T3MilestoneEvent("ev-$okPolls", "t-ok", "completed", "Done $okPolls", 1, 1000L))),
                    )
                }
                override suspend fun launchThread(target: T3MachineTarget, projectId: String?, title: String, message: String, runtimeMode: String, clientRequestId: String, modelSelection: T3ModelSelection?) =
                    Outcome.Failure(KiraError.InvalidRequest("unused"))
                override suspend fun sendMessage(target: T3MachineTarget, threadId: String, message: String, mode: String, clientRequestId: String) =
                    Outcome.Failure(KiraError.InvalidRequest("unused"))
                override suspend fun interruptRun(target: T3MachineTarget, threadId: String, runId: String, stop: Boolean, clientRequestId: String) =
                    Outcome.Failure(KiraError.InvalidRequest("unused"))
            }
            val machines = MachineService(store, secrets, transport, DestinationPolicy())
            val stuck = assertIs<Outcome.Success<dev.kira.core.database.db.T3_machine>>(
                machines.pairMachine("Stuck", "https://stuck.ts.net/mcp", "env-stuck", "cid-1", "tok-1"),
            ).value
            val ok = assertIs<Outcome.Success<dev.kira.core.database.db.T3_machine>>(
                machines.pairMachine("Ok", "https://ok.ts.net/mcp", "env-ok", "cid-2", "tok-2"),
            ).value
            val spaceId = SpaceId(store.spaces.list().first().id)
            val monitor = T3Monitor(store, T3Projection(store, machines, transport), KiraClock.System, pollDeadlineMillis = 5_000)
            // The stalled machine is watched first, so it is polled first.
            monitor.watch(stuck.id, "t-stuck", spaceId)
            monitor.watch(ok.id, "t-ok", spaceId)

            assertEquals(1, monitor.pollWatchedMachines())
            assertEquals(1, monitor.pollWatchedMachines(), "the next tick runs too")
            assertEquals(2, stalledPolls)
            assertEquals(2, okPolls)
            assertEquals(2, store.notifications.listActiveInbox().count { "/machines/${ok.id}/" in it.deep_link }, "both of the working machine's milestones reached the Inbox")
        } finally {
            store.close()
            dir.deleteRecursively()
        }
    }

    /**
     * Issue #120: a machine refresh lists threads as summaries without items, and it wrote that empty list and the
     * summary's position over the cached transcript, so the cache lost its messages and the next sync skipped them.
     */
    @Test fun refreshingTheMachineListKeepsEachThreadsCachedTranscript() = runTest {
        val dir = Files.createTempDirectory("kira-t3-refresh").toFile()
        val secrets = InMemorySecretStore()
        val store = (KiraStoreOpener(JvmEncryptedDriverFactory(dir), StoreKeyProvider(secrets), "0.1.0-test").open() as StoreOpenResult.Opened).store
        try {
            val readAfter = mutableListOf<Long>()
            var remote = listOf(T3ThreadItem(1, "user", "Run the tests"), T3ThreadItem(2, "assistant", "All 40 pass"), T3ThreadItem(3, "user", "Ship it"))
            val transport = object : T3TransportPort {
                override suspend fun readEnvironment(target: T3MachineTarget) = Outcome.Success(T3EnvironmentInfo("env-1", "Mac", "0.1.13"))
                override suspend fun listProjects(target: T3MachineTarget) = Outcome.Success(emptyList<T3ProjectDto>())
                // A summary: title, status and the remote's latest position, never the items.
                override suspend fun listThreads(target: T3MachineTarget) =
                    Outcome.Success(listOf(T3ThreadDto("t1", null, "Release", "idle", remote.last().position)))
                override suspend fun readThread(target: T3MachineTarget, threadId: String, afterPosition: Long): Outcome<T3ThreadDto> {
                    readAfter += afterPosition
                    val items = remote.filter { it.position > afterPosition }
                    return Outcome.Success(T3ThreadDto(threadId, null, "Release", "idle", remote.last().position, items = items))
                }
                override suspend fun pollEvents(target: T3MachineTarget, cursor: String?) = Outcome.Success(T3PollResult(cursor, false, emptyList()))
                override suspend fun launchThread(target: T3MachineTarget, projectId: String?, title: String, message: String, runtimeMode: String, clientRequestId: String, modelSelection: T3ModelSelection?) =
                    Outcome.Failure(KiraError.InvalidRequest("unused"))
                override suspend fun sendMessage(target: T3MachineTarget, threadId: String, message: String, mode: String, clientRequestId: String) =
                    Outcome.Failure(KiraError.InvalidRequest("unused"))
                override suspend fun interruptRun(target: T3MachineTarget, threadId: String, runId: String, stop: Boolean, clientRequestId: String) =
                    Outcome.Failure(KiraError.InvalidRequest("unused"))
            }
            val machines = MachineService(store, secrets, transport, DestinationPolicy())
            val machine = assertIs<Outcome.Success<dev.kira.core.database.db.T3_machine>>(
                machines.pairMachine("Mac", "https://mac.ts.net/mcp", "env-1", "cid-1", "tok-1"),
            ).value
            val projection = T3Projection(store, machines, transport)
            fun cachedPositions() = projection.cachedItems(machine.id, "t1").map { it.position }

            // A thread first seen in the list has no transcript yet, so its first sync reads from the start.
            assertIs<Outcome.Success<*>>(projection.refreshMachine(machine.id))
            assertIs<Outcome.Success<*>>(projection.syncThread(machine.id, "t1"))
            assertEquals(listOf(-1L), readAfter)
            assertEquals(listOf(1L, 2L, 3L), cachedPositions())

            // Refreshing the list keeps the transcript and where it was read through.
            assertIs<Outcome.Success<*>>(projection.refreshMachine(machine.id))
            assertEquals(listOf(1L, 2L, 3L), cachedPositions())
            assertEquals(3L, store.t3.getThread(machine.id, "t1")!!.last_position)

            // A new remote message: the list moves on, and the next sync reads only what follows the transcript.
            remote = remote + T3ThreadItem(4, "assistant", "Released 1.2.0")
            assertIs<Outcome.Success<*>>(projection.refreshMachine(machine.id))
            assertIs<Outcome.Success<*>>(projection.syncThread(machine.id, "t1"))
            assertEquals(listOf(-1L, 3L), readAfter)
            assertEquals(listOf(1L, 2L, 3L, 4L), cachedPositions())
        } finally {
            store.close()
            dir.deleteRecursively()
        }
    }
}
