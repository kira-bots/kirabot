package dev.kira.app

import dev.kira.app.di.isolatedKira
import dev.kira.security.secrets.SecretRef
import dev.kira.core.testing.InMemorySecretStore
import dev.kira.domain.t3.T3ConnectionStatus
import dev.kira.domain.t3.T3ModeLimit
import dev.kira.security.oauth.DesktopOAuthBrowser
import dev.kira.ui.machines.MachineAccess
import dev.kira.ui.machines.MachinePairingInput
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.File
import java.net.URI
import java.net.URLDecoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.util.Collections
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The app's own pairing path against a real T3 Code server (#55): the Machines sheet's controller action, the production
 * [T3PairingFlow], and the real desktop loopback listener. The test plays only the machine owner in the browser: it
 * opens the authorization URL Kira hands the browser, enters a one-time pairing code on T3's approval page, and follows
 * T3's redirect to Kira's loopback port, as a browser would.
 *
 * Runs in the `t3-real` job of `integration.yml`, which starts T3 Code and mints `KIRA_T3_UI_CODE`; elsewhere it
 * returns at once and makes no network call.
 */
class T3PairingRealServerTest {
    private val json = Json { ignoreUnknownKeys = true }
    private val http: HttpClient = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build()

    @Test fun theMachinesSheetPairsARealT3Server() {
        val base = System.getenv("KIRA_T3_URL")?.trim()?.trimEnd('/').orEmpty()
        val code = System.getenv("KIRA_T3_UI_CODE").orEmpty()
        if (base.isEmpty() || code.isEmpty()) return
        val ownerSteps = Collections.synchronizedList(mutableListOf<String>())

        /** The owner's browser: authorize → approval page → decision with the pairing code → redirect to Kira. */
        val browser = DesktopOAuthBrowser { authorizeUrl ->
            thread(isDaemon = true) {
                runCatching {
                    val authorize = http.send(HttpRequest.newBuilder(URI(authorizeUrl)).GET().build(), HttpResponse.BodyHandlers.ofString())
                    ownerSteps += "authorize HTTP ${authorize.statusCode()} to approval page=${"connect-agent" in authorize.headers().firstValue("location").orElse("")}"
                    val decisionBody = buildJsonObject {
                        put("authorization", buildJsonObject { queryParams(URI(authorizeUrl).rawQuery).forEach { (k, v) -> put(k, v) } })
                        put("decision", buildJsonObject { put("_tag", "pairing-code"); put("access", "approval-required"); put("code", code) })
                    }.toString()
                    val decision = http.send(
                        HttpRequest.newBuilder(URI("$base/oauth/mcp/decision"))
                            .header("content-type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(decisionBody))
                            .build(),
                        HttpResponse.BodyHandlers.ofString(),
                    )
                    val redirectTo = json.parseToJsonElement(decision.body()).jsonObject["redirectTo"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    ownerSteps += "decision HTTP ${decision.statusCode()} redirects to loopback=${redirectTo.startsWith("http://127.0.0.1:")}"
                    val landed = http.send(HttpRequest.newBuilder(URI(redirectTo)).GET().build(), HttpResponse.BodyHandlers.ofString())
                    ownerSteps += "loopback page HTTP ${landed.statusCode()}: ${landed.body()}"
                }.onFailure { ownerSteps += "owner browser failed: ${it::class.simpleName}" }
            }
            true
        }

        val directory = Files.createTempDirectory("kira-t3-ui").toFile()
        val secrets = InMemorySecretStore()
        val report = StringBuilder("\n## Pairing from the Machines sheet (production flow)\n\n")
        runBlocking {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                withTimeout(120_000) {
                    val kira = isolatedKira(testPlatform(directory, secrets, oauthBrowser = browser))
                    val controller = KiraAppController(kira.koin, scope)
                    val rt = assertNotNull(controller.start())
                    controller.openMachinePairing()
                    controller.pairMachine(
                        MachinePairingInput("CI machine", base, MachineAccess.SUPERVISED, fullAccessConfirmed = false),
                        donePage = "Kira is paired with this machine.",
                    )
                    val outcome = controller.ui.first { it.machinePairing == null || it.machinePairing?.busy == false }
                    ownerSteps.toList().forEach { report.append("- $it\n") }
                    assertNull(outcome.machinePairing, "pairing failed: ${outcome.machinePairing?.problem}; owner: $ownerSteps")

                    val machine = rt.store.t3.listMachines().single()
                    assertEquals("CI machine", machine.label)
                    assertEquals("$base/mcp", machine.endpoint_url)
                    assertEquals(T3ModeLimit.SUPERVISED.wire, machine.mode_limit)
                    assertEquals(T3ConnectionStatus.CONNECTED.wire, machine.status, "health check after pairing")
                    assertTrue(machine.environment_id.isNotBlank(), "the T3 environment ID is pinned")
                    assertNull(secrets.get(SecretRef("t3/pairing")), "the probe token is deleted")
                    assertTrue(ownerSteps.any { it.startsWith("loopback page HTTP 200: Kira is paired") }, "the browser saw Kira's page: $ownerSteps")
                    controller.refreshAll()
                    assertEquals(listOf("CI machine"), controller.ui.value.machines.machines.map { it.label })
                    report.append("- Result: PASS. Machine stored as `${machine.status}`, mode `${machine.mode_limit}`, environment pinned.\n")
                }
            } catch (failure: Throwable) {
                report.append("- Result: FAIL. ${failure.message?.take(300)}\n")
                throw failure
            } finally {
                scope.cancel()
                System.getenv("KIRA_T3_REPORT")?.let { File(it).appendText(report.toString()) }
                println(report)
            }
        }
    }

    private fun queryParams(raw: String?): Map<String, String> =
        raw.orEmpty().split('&').filter { it.isNotEmpty() }.associate {
            URLDecoder.decode(it.substringBefore('='), Charsets.UTF_8) to URLDecoder.decode(it.substringAfter('=', ""), Charsets.UTF_8)
        }
}
