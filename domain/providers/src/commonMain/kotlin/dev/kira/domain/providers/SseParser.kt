package dev.kira.domain.providers

import dev.kira.llm.core.parseSseEvents as kitParseSseEvents
import io.ktor.utils.io.ByteReadChannel
import kotlinx.coroutines.flow.Flow

typealias SseEvent = dev.kira.llm.core.SseEvent

fun ByteReadChannel.parseSseEvents(): Flow<SseEvent> = kitParseSseEvents()
