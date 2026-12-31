package dev.kira.domain.tools.effects

import dev.kira.core.common.KiraClock
import dev.kira.core.database.JvmEncryptedDriverFactory
import dev.kira.core.database.KiraStoreOpener
import dev.kira.core.database.StoreKeyProvider
import dev.kira.core.database.StoreOpenResult
import dev.kira.core.model.Effect
import dev.kira.core.model.EffectState
import dev.kira.core.model.Outcome
import dev.kira.core.model.RunId
import dev.kira.core.model.RunState
import dev.kira.core.model.SpaceId
import dev.kira.core.testing.InMemorySecretStore
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** End-to-end post-approval dispatch, startup sweep, and WAITING_APPROVAL run resumption (Issue #12). */
class EffectDispatcherTest {
    @Test fun approvesDispatchesOnceSettlesWaitingRunAndHandlesUnknownOutcomeAndStartupSweep() = runTest {
        val dir = Files.createTempDirectory("kira-dispatcher-test").toFile()
        var now = 100_000L
        val clock = KiraClock { now }
        val opener = KiraStoreOpener(JvmEncryptedDriverFactory(dir), StoreKeyProvider(InMemorySecretStore()), "0.1.0-test", clock = { now })
        val store = (opener.open() as StoreOpenResult.Opened).store
        try {
            val spaceId = SpaceId(store.spaces.list().first().id)
            val chatId = store.chats.create(spaceId.value, "Dispatch").id
            val run1 = store.runs.start(chatId, "m1")
            store.runs.transition(run1.id, RunState.RUNNING.wire, RunState.WAITING_APPROVAL.wire)

            var reconciledCalled = 0
            val reconciler = object : Reconciler {
                override fun handles(kind: String) = kind == "t3.send"
                override suspend fun reconcile(effect: Effect): ReconcileResult {
                    reconciledCalled++
                    return ReconcileResult.SUCCEEDED
                }
            }
            val broker = EffectBroker(store, clock, TaintTracker(store), reconcilers = listOf(reconciler))
            val settled = mutableListOf<Effect>()
            var execCalls = 0
            var failUnknown = false
            val dispatcher = EffectDispatcher(
                store = store,
                broker = broker,
                initialExecutors = mapOf(
                    "t3.send" to EffectExecutor {
                        execCalls++
                        if (failUnknown) DispatchResult.Unknown("connection killed mid-dispatch")
                        else DispatchResult.Succeeded("run:t3_1")
                    },
                ),
                onEffectSettled = { settled += it },
            )

            // 1. Propose -> NeedsApproval -> approveAndDispatch -> Succeeded + run settles to COMPLETED
            val p1 = assertIs<Proposal.NeedsApproval>(
                (broker.proposer.propose(
                    EffectRequest(spaceId, RunId(run1.id), "t3.send", "t3_thread_send", "m1/t1", buildJsonObject { put("message", "go") }),
                ) as Outcome.Success).value,
            )
            val d1 = assertIs<Outcome.Success<Effect>>(dispatcher.approveAndDispatch(p1.effect.id)).value
            assertEquals(EffectState.SUCCEEDED, d1.state)
            assertEquals(1, execCalls)
            assertEquals(RunState.COMPLETED.wire, store.runs.get(run1.id)!!.state)
            assertEquals(1, settled.size)

            // 2. Second effect hits OUTCOME_UNKNOWN -> run settles to FAILED -> startupSweep reconciles it!
            failUnknown = true
            val run2 = store.runs.start(chatId, "m2")
            store.runs.transition(run2.id, RunState.RUNNING.wire, RunState.WAITING_APPROVAL.wire)
            val p2 = assertIs<Proposal.NeedsApproval>(
                (broker.proposer.propose(
                    EffectRequest(spaceId, RunId(run2.id), "t3.send", "t3_thread_send", "m1/t1", buildJsonObject { put("message", "go2") }),
                ) as Outcome.Success).value,
            )
            val d2 = assertIs<Outcome.Success<Effect>>(dispatcher.approveAndDispatch(p2.effect.id)).value
            assertEquals(EffectState.OUTCOME_UNKNOWN, d2.state)
            assertEquals(RunState.FAILED.wire, store.runs.get(run2.id)!!.state)

            // Add a third proposal that expires before startupSweep
            val p3 = assertIs<Proposal.NeedsApproval>(
                (broker.proposer.propose(
                    EffectRequest(spaceId, null, "t3.send", "t3_thread_send", "m1/t2", buildJsonObject { put("message", "stale") }),
                ) as Outcome.Success).value,
            )
            now += EffectBroker.PROPOSAL_TTL_MILLIS + 1_000L

            val report = dispatcher.startupSweep()
            assertEquals(1, report.expiredCount)
            assertEquals(EffectState.EXPIRED.wire, store.effects.get(p3.effect.id.value)!!.state)
            assertEquals(1, reconciledCalled)
            assertEquals(ReconcileResult.SUCCEEDED, report.reconciled[p2.effect.id])
            assertEquals(EffectState.RECONCILED_SUCCEEDED.wire, store.effects.get(p2.effect.id.value)!!.state)

            // Guardrail: pre-existing orphaned APPROVED daemon-bridged effects (`run_id = "turn_..."`)
            // are marked EXPIRED on startupSweep and NEVER auto-executed!
            var orphanDispatched = 0
            dispatcher.registerExecutor("mcp.call") {
                orphanDispatched++
                DispatchResult.Succeeded("should-never-run")
            }
            val orphaned = assertIs<Proposal.PreApproved>(
                (broker.proposer.propose(
                    EffectRequest(
                        spaceId = spaceId,
                        runId = RunId("turn_1798732000_1"),
                        kind = "mcp.call",
                        tool = "mcp_t3_read",
                        target = "t3code/t3_thread_read",
                        args = buildJsonObject { put("threadId", "th-1") },
                        trustedTarget = true,
                        autoApproveTrusted = true,
                    ),
                ) as Outcome.Success).value,
            )
            assertEquals(EffectState.APPROVED.wire, store.effects.get(orphaned.effect.id.value)!!.state)
            val sweep2 = dispatcher.startupSweep()
            assertEquals(1, sweep2.expiredCount)
            assertEquals(0, orphanDispatched, "Orphaned daemon-bridged approved effect must NEVER auto-execute on startup")
            assertEquals(EffectState.EXPIRED.wire, store.effects.get(orphaned.effect.id.value)!!.state)

            // Guardrail: expireAwaitingApproval cleanly expires timed-out bridged approvals so late taps fail cleanly.
            val p4 = assertIs<Proposal.NeedsApproval>(
                (broker.proposer.propose(
                    EffectRequest(spaceId, RunId("turn_1798732000_2"), "mcp.call", "mcp_t3_send", "t3code/t3_thread_send", buildJsonObject {}),
                ) as Outcome.Success).value,
            )
            assertTrue(broker.expireAwaitingApproval(p4.effect.id, "bridged approval timed out"))
            assertEquals(EffectState.EXPIRED.wire, store.effects.get(p4.effect.id.value)!!.state)
            assertIs<Outcome.Failure>(dispatcher.approveAndDispatch(p4.effect.id))
            assertEquals(0, orphanDispatched)
        } finally {
            store.close()
            dir.deleteRecursively()
        }
    }
}
