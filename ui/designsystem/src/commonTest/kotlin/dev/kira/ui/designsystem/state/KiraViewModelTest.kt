package dev.kira.ui.designsystem.state

import dev.kira.core.model.KiraError
import dev.kira.core.model.Outcome
import dev.kira.core.model.asFailure
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalCoroutinesApi::class)
class KiraViewModelTest {
    private data class State(val count: Int = 0, val names: List<String> = emptyList(), val saved: String? = null)

    private sealed interface Intent {
        data object Increment : Intent

        data class Save(val result: Outcome<String>) : Intent
    }

    private class Counter(names: MutableSharedFlow<String>) : KiraViewModel<State, Intent>(State()) {
        init {
            names.foldInto { copy(names = this.names + it) }
        }

        override fun onIntent(intent: Intent) {
            when (intent) {
                Intent.Increment -> update { copy(count = count + 1) }
                is Intent.Save -> launch {
                    val saved = intent.result.orReport()
                    update { copy(saved = saved) }
                }
            }
        }
    }

    @BeforeTest fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @AfterTest fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test fun intentsReduceState() = runTest {
        val vm = Counter(MutableSharedFlow())
        vm.onIntent(Intent.Increment)
        vm.onIntent(Intent.Increment)
        assertEquals(2, vm.state.value.count)
    }

    @Test fun flowsFoldIntoState() = runTest {
        val names = MutableSharedFlow<String>()
        val vm = Counter(names)
        names.emit("a")
        names.emit("b")
        assertEquals(listOf("a", "b"), vm.state.value.names)
    }

    @Test fun failuresBecomeOneTimeMessages() = runTest {
        val vm = Counter(MutableSharedFlow())
        vm.onIntent(Intent.Save(KiraError.Network().asFailure()))
        assertEquals(UiMessage("error.network", retryable = true), vm.messages.first())
        assertEquals(null, vm.state.value.saved)

        vm.onIntent(Intent.Save(Outcome.Success("done")))
        assertEquals("done", vm.state.value.saved)
    }
}
