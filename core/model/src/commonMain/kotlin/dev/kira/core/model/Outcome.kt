package dev.kira.core.model

/** Result of an external call: a value or a [KiraError]. Exceptions are reserved for bugs. */
sealed interface Outcome<out T> {
    data class Success<out T>(val value: T) : Outcome<T>

    data class Failure(val error: KiraError) : Outcome<Nothing>
}

fun <T> T.asSuccess(): Outcome<T> = Outcome.Success(this)

fun KiraError.asFailure(): Outcome<Nothing> = Outcome.Failure(this)

inline fun <T, R> Outcome<T>.map(transform: (T) -> R): Outcome<R> = when (this) {
    is Outcome.Success -> Outcome.Success(transform(value))
    is Outcome.Failure -> this
}

inline fun <T, R> Outcome<T>.flatMap(transform: (T) -> Outcome<R>): Outcome<R> = when (this) {
    is Outcome.Success -> transform(value)
    is Outcome.Failure -> this
}

inline fun <T> Outcome<T>.onFailure(action: (KiraError) -> Unit): Outcome<T> {
    if (this is Outcome.Failure) action(error)
    return this
}

fun <T> Outcome<T>.getOrNull(): T? = (this as? Outcome.Success)?.value

fun <T> Outcome<T>.errorOrNull(): KiraError? = (this as? Outcome.Failure)?.error
