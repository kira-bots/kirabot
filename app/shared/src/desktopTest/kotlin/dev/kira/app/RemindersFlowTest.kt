package dev.kira.app

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import dev.kira.app.di.isolatedKira
import dev.kira.core.model.Outcome
import dev.kira.core.testing.InMemorySecretStore
import dev.kira.domain.notifications.LocalNotifierPort
import dev.kira.domain.notifications.NotificationPermissionState
import dev.kira.domain.notifications.ScheduledOsNotification
import dev.kira.ui.settings.ModelProvider
import dev.kira.ui.settings.ModelSetupInput
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.net.InetSocketAddress
import java.nio.file.Files
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.Collections
import java.util.concurrent.Executors
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Reminders end to end through the controller (AT-REMIND-01/02, T-R1-NOTIF-01/02): a reminder made in the app or
 * asked for in chat reaches the OS notification schedule, and snooze and done update it. The OS notifier records
 * what Kira hands it; that the OS then fires it is a device test.
 */
class RemindersFlowTest {
    /** Records the schedule Kira hands the OS, as the platform notifier would receive it. */
    private class RecordingNotifier : LocalNotifierPort {
        val scheduled = MutableStateFlow<List<ScheduledOsNotification>>(emptyList())
        override suspend fun permissionState() = NotificationPermissionState.GRANTED
        override suspend fun replaceScheduled(items: List<ScheduledOsNotification>): Outcome<Int> {
            scheduled.value = items
            return Outcome.Success(items.size)
        }
        override suspend fun cancelAll() {
            scheduled.value = emptyList()
        }
    }

    /** An OpenAI-compatible model that answers "remind me" with a `reminder_create` tool call, then confirms. */
    private class Fixture(private val localIso: String) {
        val server: HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val bodies: MutableList<String> = Collections.synchronizedList(mutableListOf())

        init {
            server.createContext("/v1/models") { it.json("""{"object":"list","data":[{"id":"fixture-chat","object":"model"}]}""") }
            server.createContext("/v1/chat/completions") { exchange ->
                val body = exchange.requestBody.readBytes().decodeToString()
                bodies += body
                exchange.responseHeaders.add("Content-Type", "text/event-stream")
                exchange.sendResponseHeaders(200, 0)
                exchange.responseBody.use { out ->
                    fun event(json: String) = out.write("data: $json\n\n".encodeToByteArray())
                    fun text(text: String) = event("""{"choices":[{"index":0,"delta":{"content":"$text"}}]}""")
                    when {
                        "response_format" in body -> text(
                            """{\"retrieveMemory\":false,\"retrieveHistory\":false,\"memoryQueries\":[],\"historyQueries\":[],\"t3Machines\":[],\"mcpServers\":[],\"enableWeb\":false,\"enableCalendar\":false}""",
                        )
                        "\"role\":\"tool\"" in body -> text("Done, I will remind you.")
                        else -> {
                            val args = """{\"title\":\"Water the plants\",\"local_iso\":\"$localIso\",\"timezone\":\"UTC\"}"""
                            event("""{"choices":[{"index":0,"delta":{"role":"assistant","tool_calls":[{"index":0,"id":"call_1","type":"function","function":{"name":"reminder_create","arguments":""}}]}}]}""")
                            event("""{"choices":[{"index":0,"delta":{"tool_calls":[{"index":0,"function":{"arguments":"$args"}}]}}]}""")
                            event("""{"choices":[{"index":0,"delta":{},"finish_reason":"tool_calls"}]}""")
                            event("[DONE]")
                            return@use
                        }
                    }
                    event("""{"choices":[{"index":0,"delta":{},"finish_reason":"stop"}]}""")
                    event("[DONE]")
                }
            }
            server.executor = Executors.newCachedThreadPool()
            server.start()
        }

        val baseUrl get() = "http://127.0.0.1:${server.address.port}/v1"

        private fun HttpExchange.json(json: String) {
            val bytes = json.encodeToByteArray()
            responseHeaders.add("Content-Type", "application/json")
            sendResponseHeaders(200, bytes.size.toLong())
            responseBody.use { it.write(bytes) }
        }
    }

    private val dueLocal: LocalDateTime = LocalDateTime.now(ZoneOffset.UTC).plusHours(2).withNano(0)
    private val fixture = Fixture(dueLocal.toString())

    @AfterTest fun stop() = fixture.server.stop(0)

    private fun flowTest(body: suspend (CoroutineScope) -> Unit) = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            withTimeout(60_000) { body(scope) }
        } finally {
            scope.cancel()
        }
    }

    @Test fun aReminderMadeInTheAppIsScheduledSnoozedAndDone() = flowTest { scope ->
        val notifier = RecordingNotifier()
        val dir = Files.createTempDirectory("kira-reminders").toFile().apply { deleteOnExit() }
        val controller = KiraAppController(isolatedKira(testPlatform(dir, InMemorySecretStore(), notifier = notifier)).koin, scope)
        assertNotNull(controller.start())

        assertTrue(controller.createReminder("Call the dentist", dueLocal.toString(), "UTC"))
        val created = controller.ui.value.inbox
        assertEquals(1, created.upcomingReminderCount)
        val reminder = created.reminders.single()
        assertEquals("Call the dentist", reminder.title)
        val first = notifier.scheduled.first { it.isNotEmpty() }.single()
        assertEquals("kira://reminders/${reminder.id}", first.deepLink)
        assertEquals("KIRA_REMINDER", first.category)
        assertEquals("Call the dentist", first.title)
        assertEquals(dueLocal.toInstant(ZoneOffset.UTC).toEpochMilli(), first.triggerAtMillis)

        controller.snoozeReminder(reminder.id)
        val snoozed = notifier.scheduled.first { it.singleOrNull()?.triggerAtMillis == first.triggerAtMillis + 15 * 60_000L }.single()
        assertEquals(first.triggerAtMillis + 15 * 60_000L, snoozed.triggerAtMillis, "snooze moves it 15 minutes")
        assertEquals(1, controller.ui.first { ui -> ui.inbox.reminders.any { it.state == "snoozed" } }.inbox.upcomingReminderCount)

        controller.markReminderDone(reminder.id)
        notifier.scheduled.first { it.isEmpty() }
        val completed = controller.ui.first { ui -> ui.inbox.reminders.any { it.state == "done" } }.inbox
        assertEquals(reminder.id, completed.reminders.single().id, "the completed reminder stays in the list")
        assertEquals(0, completed.upcomingReminderCount, "a completed reminder no longer counts towards Today")
        controller.shutdown()
    }

    /**
     * Issue #135: with a completed reminder, one due within the Today window and one days later, Today counts only
     * the one due soon and the Reminders header counts the two still to fire, also after the app restarts.
     */
    @Test fun todayAndTheHeaderCountTheirOwnRemindersAcrossARestart() = flowTest { scope ->
        val dir = Files.createTempDirectory("kira-reminder-counts").toFile().apply { deleteOnExit() }
        val secrets = InMemorySecretStore()
        val first = KiraAppController(isolatedKira(testPlatform(dir, secrets, notifier = RecordingNotifier())).koin, scope)
        assertNotNull(first.start())
        assertTrue(first.createReminder("Finished already", dueLocal.toString(), "UTC"))
        assertTrue(first.createReminder("Due today", dueLocal.plusMinutes(30).toString(), "UTC"))
        assertTrue(first.createReminder("Due later", dueLocal.plusDays(3).toString(), "UTC"))
        val done = first.ui.value.inbox.reminders.single { it.title == "Finished already" }
        first.markReminderDone(done.id)
        first.ui.first { ui -> ui.inbox.reminders.any { it.state == "done" } }
        fun check(inbox: dev.kira.ui.inbox.InboxScreenState, label: String) {
            assertEquals(1, inbox.upcomingReminderCount, "$label: Today counts only the reminder due within its window")
            assertEquals(2, inbox.scheduledReminderCount, "$label: the header counts the two still to fire")
            assertEquals(3, inbox.reminders.size, "$label: the completed reminder stays listed")
        }
        check(first.ui.value.inbox, "before restart")
        first.shutdown()

        val second = KiraAppController(isolatedKira(testPlatform(dir, secrets, notifier = RecordingNotifier())).koin, scope)
        assertNotNull(second.start())
        check(second.ui.first { it.inbox.reminders.size == 3 }.inbox, "after restart")
        second.shutdown()
    }

    @Test fun askingInChatCreatesAScheduledReminder() = flowTest { scope ->
        val notifier = RecordingNotifier()
        val dir = Files.createTempDirectory("kira-reminders-chat").toFile().apply { deleteOnExit() }
        val controller = KiraAppController(isolatedKira(testPlatform(dir, InMemorySecretStore(), notifier = notifier)).koin, scope)
        assertNotNull(controller.start())
        assertTrue(controller.configureModel(ModelSetupInput(ModelProvider.COMPATIBLE, fixture.baseUrl, "", "fixture-chat", "")))

        controller.sendMessageAsync("Remind me to water the plants in two hours")
        val done = controller.ui.first { ui ->
            !ui.chat.streaming && ui.chat.messages.lastOrNull { !it.isUser }?.text?.contains("I will remind you") == true
        }
        assertTrue(fixture.bodies.any { "reminder_create" in it }, "the model was offered the reminder tool")
        controller.refreshAll()
        val reminder = controller.ui.value.inbox.reminders.single()
        assertEquals("Water the plants", reminder.title)
        assertTrue(reminder.whenLabel.startsWith(dueLocal.toString().take(16)), "due at the local time the model gave")
        val scheduled = notifier.scheduled.first { it.isNotEmpty() }.single()
        assertEquals("kira://reminders/${reminder.id}", scheduled.deepLink)
        assertEquals(dueLocal.toInstant(ZoneOffset.UTC).toEpochMilli(), scheduled.triggerAtMillis)
        assertTrue(done.chat.messages.count { it.isUser } == 1)
    }
}
