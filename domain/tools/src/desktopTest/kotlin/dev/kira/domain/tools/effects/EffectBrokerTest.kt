package dev.kira.domain.tools.effects

import dev.kira.core.common.KiraClock
import dev.kira.security.crypto.CanonicalJson
import dev.kira.security.crypto.Sha256
import dev.kira.core.database.JvmEncryptedDriverFactory
import dev.kira.core.database.KiraStore
import dev.kira.core.database.KiraStoreOpener
import dev.kira.core.database.StoreKey
import dev.kira.core.database.StoreKeyResult
import dev.kira.core.database.StoreOpenResult
import dev.kira.core.database.storeKeySource
import dev.kira.core.model.Effect
import dev.kira.core.model.EffectState
import dev.kira.core.model.KiraError
import dev.kira.core.model.Outcome
import dev.kira.core.model.RunId
import dev.kira.core.model.SpaceId
import dev.kira.core.model.errorOrNull
import dev.kira.core.model.getOrNull
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.nio.file.Files
import kotlin.coroutines.CoroutineContext
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** The effect broker on a real encrypted store (T-R1-SEC-04; AT-ORCH-03, AT-ORCH-04, AT-LIVE-04 broker part). */
class EffectBrokerTest {
    private val directory = Files.createTempDirectory("kira-effects").toFile()
    private val factory = JvmEncryptedDriverFactory(directory)
    private val keyBytes = Random.nextBytes(StoreKey.SIZE)
    private var now = 1_800_000_000_000L
    private val clock = KiraClock { now }
    private lateinit var store: KiraStore
    private var space = SpaceId("")
    private lateinit var broker: EffectBroker
    private lateinit var taint: TaintTracker

    private fun opener() = KiraStoreOpener(
        factory,
        storeKeySource { StoreKeyResult.Ready(StoreKey(keyBytes), created = false) },
        appVersion = "test",
        name = NAME,
        clock = { now },
    )

    private fun attach(opened: KiraStore, reconcilers: List<Reconciler> = emptyList()) {
        store = opened
        taint = TaintTracker(store)
        broker = EffectBroker(store, clock, taint, reconcilers, Dispatchers.Default)
    }

    @BeforeTest fun open() = runTest {
        attach(assertIs<StoreOpenResult.Opened>(opener().open()).store)
        space = SpaceId(store.spaces.list().single().id)
    }

    @AfterTest fun close() {
        store.close()
        directory.deleteRecursively()
    }

    private fun request(target: String = "laptop/thread-1", runId: RunId? = null, text: String = "run the tests") = EffectRequest(
        spaceId = space,
        runId = runId,
        kind = "t3.send_message",
        tool = "t3_send",
        target = target,
        args = buildJsonObject { put("text", text); put("attempt", 1) },
    )

    private suspend fun proposeNeedingApproval(request: EffectRequest = request()): Effect =
        assertIs<Proposal.NeedsApproval>(broker.proposer.propose(request).getOrNull()).effect

    private fun succeed(seen: MutableList<Effect>? = null) = EffectExecutor { effect ->
        seen?.add(effect)
        DispatchResult.Succeeded("receipt-1")
    }

    private fun newRun(): RunId {
        val chat = store.chats.create(space.value)
        val message = store.messages.insertUserMessage(chat.id, "c-${Random.nextInt()}", "hi").message
        return RunId(store.runs.start(chat.id, message.id).id)
    }

    @Test fun approvedEffectDispatchesOnceWithItsClientRequestId() = runTest {
        val proposed = proposeNeedingApproval()
        assertEquals(EffectState.AWAITING_APPROVAL, proposed.state)
        assertEquals(Sha256.hex(proposed.ceoJson), proposed.ceoHash)
        assertEquals(proposed.ceoJson, CanonicalJson.canonicalize(Json.parseToJsonElement(proposed.ceoJson)))

        val pending = broker.approvalSheet.pending(space).first().single()
        assertEquals(ApprovalReason.EXTERNAL_WRITE, pending.reason)
        assertEquals(JsonPrimitive("run the tests"), pending.args["text"])
        assertEquals(now + EffectBroker.PROPOSAL_TTL_MILLIS, pending.expiresAt)

        assertEquals(EffectState.APPROVED, broker.approvalSheet.approve(proposed.id).getOrNull()?.state)
        val seen = mutableListOf<Effect>()
        val done = broker.dispatch(proposed.id, succeed(seen)).getOrNull()
        assertEquals(EffectState.SUCCEEDED, done?.state)
        assertEquals(1L, done?.attempt)
        assertEquals(EffectState.DISPATCHING, seen.single().state)
        assertEquals(proposed.clientRequestId, seen.single().clientRequestId)
        assertTrue(broker.approvalSheet.pending(space).first().isEmpty())
    }

    @Test fun anApprovalCannotBeReplayed() = runTest {
        val proposed = proposeNeedingApproval()
        broker.approvalSheet.approve(proposed.id)
        val calls = mutableListOf<Effect>()
        assertIs<Outcome.Success<Effect>>(broker.dispatch(proposed.id, succeed(calls)))
        assertIs<KiraError.Policy>(broker.dispatch(proposed.id, succeed(calls)).errorOrNull())
        assertIs<KiraError.Policy>(broker.approvalSheet.approve(proposed.id).errorOrNull())
        assertEquals(1, calls.size)
    }

    @Test fun deniedEffectsNeverDispatch() = runTest {
        val proposed = proposeNeedingApproval()
        assertEquals(EffectState.DENIED, broker.approvalSheet.deny(proposed.id).getOrNull()?.state)
        val calls = mutableListOf<Effect>()
        assertIs<KiraError.Policy>(broker.dispatch(proposed.id, succeed(calls)).errorOrNull())
        assertTrue(calls.isEmpty())
    }

    @Test fun proposalsExpireAfterTenMinutes() = runTest {
        val late = proposeNeedingApproval()
        now += EffectBroker.PROPOSAL_TTL_MILLIS
        assertTrue(broker.approvalSheet.pending(space).first().isEmpty())
        assertEquals(EffectBroker.EXPIRED, broker.approvalSheet.approve(late.id).errorOrNull()?.detail)
        assertEquals(EffectState.EXPIRED, store.effects.get(late.id.value)?.state?.let { EffectState.entries.first { s -> s.wire == it } })

        // Approved in time but dispatched too late: also expired, and the executor never runs.
        val approved = proposeNeedingApproval()
        broker.approvalSheet.approve(approved.id)
        now += EffectBroker.PROPOSAL_TTL_MILLIS + 1
        val calls = mutableListOf<Effect>()
        assertEquals(EffectBroker.EXPIRED, broker.dispatch(approved.id, succeed(calls)).errorOrNull()?.detail)
        assertTrue(calls.isEmpty())
        assertEquals("expired", store.effects.get(approved.id.value)?.state)

        val stale = proposeNeedingApproval()
        now += EffectBroker.PROPOSAL_TTL_MILLIS
        assertEquals(1, broker.expireStale())
        assertEquals("expired", store.effects.get(stale.id.value)?.state)
    }

    @Test fun standingRulePreApprovesTheSameToolAndTarget() = runTest {
        val first = proposeNeedingApproval()
        broker.approvalSheet.approveAlways(first.id)
        broker.dispatch(first.id, succeed())

        val second = assertIs<Proposal.PreApproved>(broker.proposer.propose(request(text = "again")).getOrNull())
        assertEquals(EffectState.APPROVED, second.effect.state)
        assertEquals(EffectState.SUCCEEDED, broker.dispatch(second.effect.id, succeed()).getOrNull()?.state)

        // Another target still asks.
        assertIs<Proposal.NeedsApproval>(broker.proposer.propose(request(target = "laptop/thread-2")).getOrNull())
    }

    @Test fun taintForcesFreshApprovalDespiteStandingRules() = runTest {
        store.effects.addStandingRule(space.value, "t3_send", "laptop/*", expiresAt = null)
        val clean = newRun()
        assertIs<Proposal.PreApproved>(broker.proposer.propose(request(runId = clean)).getOrNull())

        val readsWeb = newRun()
        store.runs.startToolCall(readsWeb.value, "url_read", "{}", tainted = true)
        val tainted = assertIs<Proposal.NeedsApproval>(broker.proposer.propose(request(runId = readsWeb)).getOrNull())
        assertEquals(ApprovalReason.TAINTED_RUN, tainted.reason)
        assertTrue(tainted.effect.ceoJson.contains("\"taint\":true"))
        assertIs<KiraError.Policy>(broker.approvalSheet.approveAlways(tainted.effect.id).errorOrNull())

        val attachment = newRun()
        taint.mark(attachment, TaintSource.ATTACHMENT)
        assertIs<Proposal.NeedsApproval>(broker.proposer.propose(request(runId = attachment)).getOrNull())
    }

    @Test fun selectorsMatchExactlyOrByPrefix() {
        assertTrue(EffectBroker.matches("laptop/thread-1", "laptop/thread-1"))
        assertFalse(EffectBroker.matches("laptop/thread-1", "laptop/thread-10"))
        assertTrue(EffectBroker.matches("laptop/*", "laptop/thread-10"))
        assertFalse(EffectBroker.matches("laptop/*", "desktop/thread-1"))
    }

    @Test fun nonCanonicalPayloadsAreRejectedWithoutARow() = runTest {
        val bad = request().copy(args = buildJsonObject { put("ratio", 0.5) })
        assertIs<KiraError.Policy>(broker.proposer.propose(bad).errorOrNull())
        assertTrue(store.effects.inState("proposed").isEmpty())
        assertTrue(store.effects.inState("awaiting_approval").isEmpty())
    }

    @Test fun everyDispatchFailureModeEndsHonestly() = runTest {
        suspend fun approvedEffect(): Effect = proposeNeedingApproval().also { broker.approvalSheet.approve(it.id) }

        val definite = broker.dispatch(approvedEffect().id) { DispatchResult.Failed("thread closed") }.getOrNull()
        assertEquals(EffectState.FAILED, definite?.state)
        assertEquals("thread closed", definite?.lastError)

        val timeout = broker.dispatch(approvedEffect().id) { DispatchResult.Unknown("timeout") }.getOrNull()
        assertEquals(EffectState.OUTCOME_UNKNOWN, timeout?.state)

        val thrown = broker.dispatch(approvedEffect().id) { throw IllegalStateException("socket reset") }.getOrNull()
        assertEquals(EffectState.OUTCOME_UNKNOWN, thrown?.state)

        val cancelled = approvedEffect()
        val job = async(Dispatchers.Default) { broker.dispatch(cancelled.id) { awaitCancellation() } }
        while (store.effects.get(cancelled.id.value)?.state != "dispatching") yield()
        job.cancel()
        assertFailsWith<CancellationException> { job.await() }
        assertEquals("outcome_unknown", store.effects.get(cancelled.id.value)?.state)
    }

    /**
     * The cancellation in [everyDispatchFailureModeEndsHonestly] could land while `dispatching` was coming back from
     * the store dispatcher, before the code that settles it, and leave the effect `dispatching` (PR #209's CI run
     * 47609200747). Both dispatchers are drained by hand so the cancellation lands exactly in that handoff.
     */
    @Test fun aCancellationAsDispatchingCommitsStillEndsUnknown() {
        class Manual : CoroutineDispatcher() {
            private val tasks = ArrayDeque<Runnable>()
            override fun dispatch(context: CoroutineContext, block: Runnable) = synchronized(tasks) { tasks.addLast(block) }
            val pending get() = synchronized(tasks) { tasks.isNotEmpty() }
            fun drain() {
                while (true) {
                    val next = synchronized(tasks) { tasks.removeFirstOrNull() } ?: return
                    next.run()
                }
            }
        }
        val caller = Manual()
        val io = Manual()
        val handoff = EffectBroker(store, clock, taint, emptyList(), io)
        val effect = runBlocking { proposeNeedingApproval().also { broker.approvalSheet.approve(it.id) } }
        var executed = false
        val job = CoroutineScope(caller).launch { handoff.dispatch(effect.id) { executed = true; DispatchResult.Succeeded("r") } }

        // Run until `dispatching` has committed on the store dispatcher; its result now waits for the caller.
        repeat(100) {
            if (store.effects.get(effect.id.value)?.state == "dispatching" && !io.pending) return@repeat
            caller.drain()
            io.drain()
        }
        assertEquals("dispatching", store.effects.get(effect.id.value)?.state)
        assertTrue(caller.pending)

        job.cancel()
        repeat(100) {
            if (job.isCompleted) return@repeat
            caller.drain()
            io.drain()
        }
        assertTrue(job.isCancelled)
        assertFalse(executed, "a cancelled dispatch never runs the executor")
        assertEquals("outcome_unknown", store.effects.get(effect.id.value)?.state, "the effect is settled, not left dispatching")
    }

    @Test fun processDeathDuringDispatchRecoversAsUnknown() = runTest {
        val proposed = proposeNeedingApproval()
        broker.approvalSheet.approve(proposed.id)
        val approval = store.effects.approvals(proposed.id.value).single()
        // The approval is consumed and the effect is dispatching when the process dies.
        store.effects.beginDispatch(proposed.id.value, approval.id)
        store.close()

        val reopened = assertIs<StoreOpenResult.Opened>(opener().open())
        attach(reopened.store)
        assertEquals(listOf(proposed.id.value), reopened.recovery.unknownEffects)
        assertEquals("outcome_unknown", store.effects.get(proposed.id.value)?.state)
        // The consumed approval cannot be used again: a resend needs a fresh proposal and approval.
        assertIs<KiraError.Policy>(broker.dispatch(proposed.id, succeed()).errorOrNull())
    }

    @Test fun reconciliationAndUserResolution() = runTest {
        val outcomes = mutableMapOf<String, ReconcileResult>()
        store.close()
        attach(assertIs<StoreOpenResult.Opened>(opener().open()).store, listOf(
            object : Reconciler {
                override fun handles(kind: String) = kind == "t3.send_message"

                override suspend fun reconcile(effect: Effect): ReconcileResult {
                    assertEquals(EffectState.RECONCILING, effect.state)
                    return outcomes.getValue(effect.id.value)
                }
            },
        ))
        suspend fun unknownEffect(kind: String = "t3.send_message"): Effect {
            val proposed = assertIs<Proposal.NeedsApproval>(
                broker.proposer.propose(request().copy(kind = kind)).getOrNull(),
            ).effect
            broker.approvalSheet.approve(proposed.id)
            return broker.dispatch(proposed.id) { DispatchResult.Unknown("timeout") }.getOrNull()!!
        }
        val happened = unknownEffect().also { outcomes[it.id.value] = ReconcileResult.SUCCEEDED }
        val refused = unknownEffect().also { outcomes[it.id.value] = ReconcileResult.FAILED }
        val unclear = unknownEffect().also { outcomes[it.id.value] = ReconcileResult.UNKNOWN }
        val mcp = unknownEffect(kind = "mcp.call")

        val results = broker.reconcileUnknown()
        assertEquals(3, results.size)
        assertEquals("reconciled_succeeded", store.effects.get(happened.id.value)?.state)
        assertEquals("reconciled_failed", store.effects.get(refused.id.value)?.state)
        assertEquals("outcome_unknown", store.effects.get(unclear.id.value)?.state)
        assertEquals("outcome_unknown", store.effects.get(mcp.id.value)?.state)

        val resolved = broker.approvalSheet.resolveUnknown(mcp.id, happened = false).getOrNull()
        assertEquals(EffectState.USER_RESOLVED, resolved?.state)
        assertEquals("user: did not happen", resolved?.lastError)
        assertIs<KiraError.Policy>(broker.approvalSheet.resolveUnknown(happened.id, happened = true).errorOrNull())
    }

    /** AT-LIVE-04 (broker part): what the voice session receives cannot approve. */
    @Test fun theProposerCapabilityCannotApprove() {
        assertFalse((broker.proposer as Any) is ApprovalSheet)
        assertFalse(ApprovalSheet::class.java.isAssignableFrom(EffectProposer::class.java))
    }

    @Test fun approvalRoundTripIsMeasured() = runTest {
        val samples = List(50) {
            val proposed = proposeNeedingApproval()
            val start = System.nanoTime()
            broker.approvalSheet.approve(proposed.id)
            broker.dispatch(proposed.id, succeed())
            (System.nanoTime() - start) / 1_000
        }.sorted()
        // Reported for the evidence log; the ≤ 10 ms target is checked on the reference phone (T-R1-QA-04).
        println("effect approve+dispatch round trip on this runner: p50=${samples[25]}us p95=${samples[47]}us")
    }

    private companion object {
        const val NAME = "effects.db"
    }
}
