package dev.kira.app

import dev.kira.app.di.KiraRuntime
import dev.kira.core.logging.LogLevel
import dev.kira.domain.t3.T3ModeLimit
import dev.kira.ui.machines.MachinePairingInput
import dev.kira.ui.machines.MachinePairingProblem
import dev.kira.ui.machines.MachinePairingUi
import dev.kira.ui.machines.MachineUi
import dev.kira.ui.machines.T3RawItemUi
import dev.kira.ui.machines.T3ThreadUi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** How often the app asks T3 for milestones of the threads it watches. */
private const val T3_POLL_MILLIS = 20_000L

/**
 * Coordinates T3 Code machine pairing, health/quarantine/mode management, thread reading & summarization,
 * and background milestone polling.
 */
internal class T3WorkspaceCoordinator(
    private val controller: KiraAppController,
) {
    private var pairingJob: Job? = null

    /**
     * Polls T3 for the milestones of the threads Kira launched or wrote to, while the app runs, so a finished,
     * failed or waiting agent run reaches the Inbox (T-R1-T3-06). It runs on [Dispatchers.Default] so its wait is
     * wall-clock time even under a test scheduler. A failed poll is logged and tried again on the next tick.
     */
    fun watchT3Milestones(rt: KiraRuntime) {
        controller.scope.launch(Dispatchers.Default) {
            while (true) {
                delay(T3_POLL_MILLIS)
                if (!rt.t3Monitor.hasWatches()) continue
                try {
                    if (rt.t3Monitor.pollWatchedMachines() > 0) controller.refreshAll()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    rt.logs.log(LogLevel.WARN, "t3", "milestone poll failed: ${e::class.simpleName}")
                }
            }
        }
    }

    fun refreshMachine(machineId: String) {
        val rt = controller.runtime ?: return
        controller.scope.launch {
            rt.t3Projection.refreshMachine(machineId)
            controller.refreshAll()
        }
    }

    fun summarizeThread(machineId: String, threadId: String) {
        val rt = controller.runtime ?: return
        controller.scope.launch {
            rt.t3Projection.syncThread(machineId, threadId)
            rt.t3Summarizer.summarizeChanges(machineId, threadId)
            controller.refreshAll()
        }
    }

    fun unquarantineMachine(machineId: String) {
        val rt = controller.runtime ?: return
        controller.scope.launch {
            rt.t3Machines.unquarantineMachine(machineId)
            rt.t3Machines.checkHealth(machineId)
            controller.refreshAll()
        }
    }

    fun setMachineModeLimit(machineId: String, modeWire: String) {
        val rt = controller.runtime ?: return
        val limit = T3ModeLimit.entries.firstOrNull { it.wire == modeWire } ?: return
        if (limit == T3ModeLimit.FULL_ACCESS) return
        controller.scope.launch {
            rt.t3Machines.setModeLimit(machineId, limit)
            controller.refreshAll()
        }
    }

    fun removeMachine(machineId: String) {
        val rt = controller.runtime ?: return
        controller.scope.launch {
            rt.t3Machines.removeMachine(machineId)
            controller.refreshAll()
        }
    }

    fun openMachinePairing() {
        if (controller.runtime == null) return
        controller._ui.update { it.copy(machinePairing = it.machinePairing ?: MachinePairingUi()) }
    }

    /** Pairs a T3 Code machine through its approval page in the browser (#55); [donePage] is shown there afterwards. */
    fun pairMachine(input: MachinePairingInput, donePage: String) {
        val rt = controller.runtime ?: return
        if (pairingJob?.isActive == true) return
        val mode = T3ModeLimit.entries.firstOrNull { it.wire == input.access.wire } ?: return
        controller._ui.update { it.copy(machinePairing = MachinePairingUi(busy = true)) }
        pairingJob = controller.scope.launch {
            val result = try {
                rt.t3Pairing.pair(input.name, input.address, mode, input.fullAccessConfirmed, controller.oauthBrowser(), donePage)
            } catch (e: CancellationException) {
                controller._ui.update { s -> s.copy(machinePairing = s.machinePairing?.let { MachinePairingUi(problem = MachinePairingProblem.CANCELLED) }) }
                throw e
            }
            when (result) {
                is T3PairingFlow.Result.Paired -> {
                    controller._ui.update { it.copy(machinePairing = null) }
                    controller.refreshAll()
                }
                is T3PairingFlow.Result.Failed -> {
                    rt.logs.log(LogLevel.INFO, "t3", "pairing stopped: ${result.reason} ${result.detail.orEmpty()}".trim())
                    val problem = result.reason.toMachineProblem()
                    controller._ui.update { s -> s.copy(machinePairing = s.machinePairing?.let { MachinePairingUi(problem = problem) }) }
                }
            }
        }
    }

    /** Stops waiting for the browser; the sheet stays open and says pairing was cancelled. */
    fun cancelMachinePairing() {
        pairingJob?.cancel()
    }

    fun dismissMachinePairing() {
        pairingJob?.cancel()
        controller._ui.update { it.copy(machinePairing = null) }
    }

    suspend fun readThreadItems(machineId: String, threadId: String): List<T3RawItemUi> {
        val rt = controller.runtime ?: return emptyList()
        return withContext(Dispatchers.Default) {
            val cached = rt.t3Projection.cachedItems(machineId, threadId)
            val items = if (cached.isNotEmpty()) {
                cached
            } else {
                rt.t3Projection.syncThread(machineId, threadId)
                rt.t3Projection.cachedItems(machineId, threadId)
            }
            items.map { T3RawItemUi(it.position, it.role, it.text) }
        }
    }

    fun buildMachinesAndThreadsUi(rt: KiraRuntime): Pair<List<MachineUi>, List<T3ThreadUi>> {
        val machines = rt.store.t3.listMachines()
        val threadsByMachine = machines.associate { m -> m.id to rt.store.t3.listThreads(m.id) }
        val machineUis = machines.map { m ->
            MachineUi(
                id = m.id,
                label = m.label,
                endpointUrl = m.endpoint_url,
                status = m.status,
                modeLimit = m.mode_limit,
                threadCount = threadsByMachine[m.id].orEmpty().size,
                quarantined = m.quarantined != 0L,
            )
        }
        val threadUis = machines.flatMap { m ->
            threadsByMachine[m.id].orEmpty().map { t ->
                val cp = rt.store.t3.getCheckpoint(m.id, t.thread_id)
                val bullets = cp?.summary_text?.lines()?.filter { it.isNotBlank() }.orEmpty()
                T3ThreadUi(m.id, t.thread_id, t.title, t.status, bullets)
            }
        }
        return machineUis to threadUis
    }
}

private fun RemoteSignInFailure.toMachineProblem(): MachinePairingProblem = when (this) {
    RemoteSignInFailure.INVALID_URL -> MachinePairingProblem.INVALID_URL
    RemoteSignInFailure.NEEDS_HTTPS -> MachinePairingProblem.NEEDS_HTTPS
    RemoteSignInFailure.UNREACHABLE -> MachinePairingProblem.UNREACHABLE
    RemoteSignInFailure.NO_SIGN_IN, RemoteSignInFailure.NOT_SUPPORTED -> MachinePairingProblem.NOT_T3
    RemoteSignInFailure.BROWSER_UNAVAILABLE -> MachinePairingProblem.BROWSER_UNAVAILABLE
    RemoteSignInFailure.CANCELLED -> MachinePairingProblem.CANCELLED
    RemoteSignInFailure.DENIED -> MachinePairingProblem.DENIED
    RemoteSignInFailure.FAILED -> MachinePairingProblem.FAILED
}
