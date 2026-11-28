package dev.kira.core.database

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers

actual val storeDispatcher: CoroutineDispatcher get() = Dispatchers.IO
