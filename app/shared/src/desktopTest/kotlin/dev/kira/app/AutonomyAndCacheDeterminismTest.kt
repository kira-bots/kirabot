package dev.kira.app

import dev.kira.agent.tools.SyncedChatMessageDto
import dev.kira.app.di.isolatedKira
import dev.kira.core.common.KiraClock
import dev.kira.core.model.ChatId
import dev.kira.core.model.KiraError
import dev.kira.core.model.Outcome
import dev.kira.core.model.RunId
import dev.kira.core.model.SpaceId
import dev.kira.core.testing.InMemorySecretStore
import dev.kira.domain.notifications.CalendarCreateTool
import dev.kira.domain.notifications.CalendarDeleteTool
import dev.kira.domain.notifications.CalendarEventDto
import dev.kira.domain.notifications.CalendarPort
import dev.kira.domain.notifications.CalendarUpdateTool
import dev.kira.domain.orchestrator.KiraThreadDeleteTool
import dev.kira.domain.orchestrator.KiraThreadGetMainTool
import dev.kira.domain.orchestrator.KiraThreadSpawnTool
import dev.kira.domain.orchestrator.KiraThreadUpdateTool
import dev.kira.domain.orchestrator.THREAD_EFFORT_SETTING_PREFIX
import dev.kira.domain.orchestrator.THREAD_SYSTEM_PROMPT_SETTING_PREFIX
import dev.kira.domain.orchestrator.ToolContext
import dev.kira.domain.orchestrator.ToolOutcome
import dev.kira.domain.orchestrator.ToolScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Regression tests covering:
 * - P0-2: Sticky `ToolScope.DEBUG_DIAGNOSTICS` in `TurnToolRouter` (prevents mid-conversation tool-array cache busting).
 * - P0-4: `SyncedChatMessageDto` encodes default `state = "complete"` when serialized with `encodeDefaults = true`.
 * - Part B #3: Complete thread controls (`kira_thread_spawn` with `effort`/`system_prompt`, `kira_thread_get_main`, `kira_thread_update`, `kira_thread_delete` protecting Main thread).
 * - Part B #4: Calendar CRUD tools (`calendar_create`, `calendar_update`, `calendar_delete`).
 */
class AutonomyAndCacheDeterminismTest {
    private val tempDir: File = Files.createTempDirectory("kira-autonomy-cache-test").toFile()

    @AfterTest
    fun cleanUp() {
        tempDir.deleteRecursively()
    }

    @Test
    fun syncedChatPushAlwaysEncodesDefaultStateComplete() {
        val wireJson = Json { ignoreUnknownKeys = true; explicitNulls = false; encodeDefaults = true }
        val dto = SyncedChatMessageDto(
            spaceId = "space_1",
            chatId = "chat_1",
            messageId = "msg_u1",
            role = "user",
            text = "Hello daemon",
        )
        val encoded = wireJson.encodeToString(dto)
        assertTrue(
            encoded.contains("\"state\":\"complete\""),
            "SyncedChatMessageDto must serialize explicit state=complete so daemon sync.chat_push never returns HTTP 400: $encoded",
        )
    }

    @Test
    fun debugDiagnosticsScopeStaysStickyAcrossSubsequentTurns() = runTest {
        val secrets = InMemorySecretStore()
        val controller = KiraAppController(isolatedKira(testPlatform(tempDir, secrets)).koin, backgroundScope)
        try {
            val rt = assertNotNull(controller.start())
            val sid = SpaceId(rt.store.spaces.list().first().id)
            val cid = ChatId(rt.store.chats.create(sid.value, "Diagnostics Sticky Test").id)

            val firstScopes = rt.turnRouter.scopesFor(sid, cid, "Check the debug logs and diagnostics export")
            assertTrue(ToolScope.DEBUG_DIAGNOSTICS in firstScopes, "Expected DEBUG_DIAGNOSTICS on diagnostic turn")

            val followUpScopes = rt.turnRouter.scopesFor(sid, cid, "Thanks, what about the next step?")
            assertTrue(
                ToolScope.DEBUG_DIAGNOSTICS in followUpScopes,
                "DEBUG_DIAGNOSTICS must remain sticky in the chat so tools[] never shrinks and busts prompt cache",
            )
        } finally {
            controller.shutdown()
        }
    }

    @Test
    fun threadControlToolsCoverMainLookupEffortUpdateAndDeleteGuard() = runTest {
        val secrets = InMemorySecretStore()
        val controller = KiraAppController(isolatedKira(testPlatform(tempDir, secrets)).koin, backgroundScope)
        try {
            val rt = assertNotNull(controller.start())
            val sid = SpaceId(rt.store.spaces.list().first().id)
            val home = rt.store.chats.ensureHome(sid.value)
            val ctx = ToolContext(
                spaceId = sid,
                chatId = ChatId(home.id),
                runId = RunId("turn_t1"),
                isTainted = false,
            )

            // 1. kira_thread_get_main returns the Space's Main thread.
            val mainRes = assertIs<ToolOutcome.Result>(KiraThreadGetMainTool(rt.store).invoke(ctx, buildJsonObject {}))
            assertEquals(home.id, mainRes.data["chat_id"]?.jsonPrimitive?.content)
            assertEquals("true", mainRes.data["is_main"]?.jsonPrimitive?.content)

            // 2. kira_thread_spawn persists effort + system_prompt.
            val spawnRes = assertIs<ToolOutcome.Result>(
                KiraThreadSpawnTool(rt.store, KiraClock.System).invoke(
                    ctx,
                    buildJsonObject {
                        put("title", "Nightly Watcher")
                        put("effort", "high")
                        put("system_prompt", "Monitor alerts concisely.")
                    },
                ),
            )
            val spawnedId = spawnRes.data["chat_id"]?.jsonPrimitive?.content.orEmpty()
            assertTrue(spawnedId.isNotBlank())
            assertEquals("high", rt.store.settings.get("$THREAD_EFFORT_SETTING_PREFIX$spawnedId"))
            assertEquals("Monitor alerts concisely.", rt.store.settings.get("$THREAD_SYSTEM_PROMPT_SETTING_PREFIX$spawnedId"))

            // 3. kira_thread_update updates title + effort.
            val updateRes = assertIs<ToolOutcome.Result>(
                KiraThreadUpdateTool(rt.store).invoke(
                    ctx,
                    buildJsonObject {
                        put("chat_id", spawnedId)
                        put("title", "Nightly Watcher v2")
                        put("effort", "low")
                    },
                ),
            )
            assertEquals("Nightly Watcher v2", updateRes.data["title"]?.jsonPrimitive?.content)
            assertEquals("low", rt.store.settings.get("$THREAD_EFFORT_SETTING_PREFIX$spawnedId"))

            // 4. kira_thread_delete refuses to delete Main thread, succeeds on child thread.
            val deleteMain = KiraThreadDeleteTool(rt.store).invoke(ctx, buildJsonObject { put("chat_id", home.id) })
            assertIs<ToolOutcome.Error>(deleteMain)
            assertEquals("cannot_delete_main", deleteMain.code)

            val deleteChild = assertIs<ToolOutcome.Result>(
                KiraThreadDeleteTool(rt.store).invoke(ctx, buildJsonObject { put("chat_id", spawnedId) }),
            )
            assertEquals("true", deleteChild.data["deleted"]?.jsonPrimitive?.content)
        } finally {
            controller.shutdown()
        }
    }

    @Test
    fun calendarWriteToolsCreateUpdateAndDeleteEvents() = runTest {
        val events = linkedMapOf<String, CalendarEventDto>()
        val fakeCalendar = object : CalendarPort {
            override val isSupported: Boolean = true
            override suspend fun readEvents(fromEpochMillis: Long, toEpochMillis: Long): Outcome<List<CalendarEventDto>> =
                Outcome.Success(events.values.toList())

            override suspend fun createEvent(
                title: String,
                startEpochMillis: Long,
                endEpochMillis: Long,
                allDay: Boolean,
                location: String?,
                notes: String?,
                calendarName: String?,
            ): Outcome<CalendarEventDto> {
                val id = "ev_${events.size + 1}"
                val dto = CalendarEventDto(id, title, startEpochMillis, endEpochMillis, location, calendarName ?: "Personal", allDay)
                events[id] = dto
                return Outcome.Success(dto)
            }

            override suspend fun updateEvent(
                eventId: String,
                title: String?,
                startEpochMillis: Long?,
                endEpochMillis: Long?,
                allDay: Boolean?,
                location: String?,
                notes: String?,
            ): Outcome<CalendarEventDto> {
                val existing = events[eventId] ?: return Outcome.Failure(KiraError.Validation("not_found"))
                val updated = existing.copy(
                    title = title ?: existing.title,
                    startEpochMillis = startEpochMillis ?: existing.startEpochMillis,
                    endEpochMillis = endEpochMillis ?: existing.endEpochMillis,
                    allDay = allDay ?: existing.allDay,
                    location = location ?: existing.location,
                )
                events[eventId] = updated
                return Outcome.Success(updated)
            }

            override suspend fun deleteEvent(eventId: String): Outcome<Boolean> =
                if (events.remove(eventId) != null) Outcome.Success(true) else Outcome.Failure(KiraError.Validation("not_found"))
        }

        val ctx = ToolContext(spaceId = SpaceId("space_1"), chatId = ChatId("chat_1"), runId = RunId("turn_c1"), isTainted = false)
        val createRes = assertIs<ToolOutcome.Result>(
            CalendarCreateTool(fakeCalendar).invoke(
                ctx,
                buildJsonObject {
                    put("title", "Dentist")
                    put("start_ms", 1_800_000_000_000L)
                    put("location", "Downtown Clinic")
                },
            ),
        )
        val evId = createRes.data["id"]?.jsonPrimitive?.content.orEmpty()
        assertEquals("ev_1", evId)
        assertEquals("Dentist", events[evId]?.title)

        val updateRes = assertIs<ToolOutcome.Result>(
            CalendarUpdateTool(fakeCalendar).invoke(
                ctx,
                buildJsonObject {
                    put("event_id", evId)
                    put("title", "Dentist (Rescheduled)")
                },
            ),
        )
        assertEquals("Dentist (Rescheduled)", updateRes.data["title"]?.jsonPrimitive?.content)
        assertEquals("Dentist (Rescheduled)", events[evId]?.title)

        val deleteRes = assertIs<ToolOutcome.Result>(
            CalendarDeleteTool(fakeCalendar).invoke(ctx, buildJsonObject { put("event_id", evId) }),
        )
        assertEquals("true", deleteRes.data["deleted"]?.jsonPrimitive?.content)
        assertTrue(events.isEmpty())
    }
}
