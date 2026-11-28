package dev.kira.ui.machines

import kotlin.test.Test
import kotlin.test.assertEquals

class MachinesScreenStateTest {
    @Test fun machinesStateHoldsConnectedMachinesAndCitedThreads() {
        val state = MachinesScreenState(
            machines = listOf(MachineUi("m1", "Mac Studio", "https://mac.ts.net/mcp", "connected", "supervised", 2)),
            threads = listOf(T3ThreadUi("m1", "t1", "Build CI", "running", listOf("[pos:4] Tests passed"))),
        )
        assertEquals("supervised", state.machines.single().modeLimit)
        assertEquals(1, state.threads.single().citedDeltaBullets.size)
    }
}
