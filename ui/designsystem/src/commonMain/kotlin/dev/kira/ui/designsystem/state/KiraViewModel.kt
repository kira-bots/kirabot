package dev.kira.ui.designsystem.state

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.kira.core.model.KiraError
import dev.kira.core.model.Outcome
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** A one-time message for the screen, such as an error snackbar. [key] selects the localized text. */
@Immutable
data class UiMessage(val key: String, val retryable: Boolean)

/**
 * The base screen ViewModel (T-R1-CORE-01, architecture §3): unidirectional state. The screen renders
 * [state] and sends intents to [onIntent]. Authoritative data stays in the store; the ViewModel only derives
 * screen state from domain `Flow`s, so a process kill loses nothing.
 *
 * Long work (streams, voice, T3 polling) belongs to domain services, not here: [launch] is for short calls
 * that end with the screen.
 */
abstract class KiraViewModel<S : Any, in I : Any>(initial: S) : ViewModel() {
    private val current = MutableStateFlow(initial)
    val state: StateFlow<S> = current.asStateFlow()

    private val oneTime = Channel<UiMessage>(Channel.BUFFERED)

    /** Messages shown once (snackbars). Collected by one screen. */
    val messages: Flow<UiMessage> = oneTime.receiveAsFlow()

    abstract fun onIntent(intent: I)

    protected fun update(reducer: S.() -> S) = current.update(reducer)

    protected fun launch(block: suspend CoroutineScope.() -> Unit): Job = viewModelScope.launch(block = block)

    /** Folds every value of this flow into the state while the ViewModel lives. */
    protected fun <T> Flow<T>.foldInto(reducer: S.(T) -> S): Job = viewModelScope.launch {
        collect { value -> current.update { it.reducer(value) } }
    }

    /** The value on success. On failure, posts the error as a [UiMessage] and returns null. */
    protected suspend fun <T> Outcome<T>.orReport(): T? = when (this) {
        is Outcome.Success -> value
        is Outcome.Failure -> {
            report(error)
            null
        }
    }

    protected suspend fun report(error: KiraError) {
        oneTime.send(UiMessage(error.messageKey, error.retryable))
    }
}
