package dev.kira.core.database

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO

actual val storeDispatcher: CoroutineDispatcher get() = Dispatchers.IO
