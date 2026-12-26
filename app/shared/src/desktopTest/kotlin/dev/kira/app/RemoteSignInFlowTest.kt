package dev.kira.app

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import dev.kira.app.di.isolatedKira
import dev.kira.security.net.EgressPurpose
import dev.kira.security.secrets.SecretRef
import dev.kira.core.testing.InMemorySecretStore
import dev.kira.security.oauth.DesktopOAuthBrowser
import dev.kira.ui.machines.MachineAccess
import dev.kira.ui.machines.MachinePairingInput
import dev.kira.ui.machines.MachinePairingProblem
import dev.kira.ui.mcp.McpConnectInput
import dev.kira.ui.mcp.McpConnectProblem
import dev.kira.ui.mcp.McpConnectUi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.net.InetSocketAddress
import java.net.URI
import java.net.URLDecoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.util.Collections
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Adding an MCP server and pairing a T3 machine from the app (#55), through the controller, the production flows, the
 * real desktop loopback listener and a local OAuth-protected MCP server. The "browser" follows the authorization
 * redirect the way a real one does, so the code reaches Kira only through its loopback port.
 */
class RemoteSignInFlowTest {
    private class Fixture {
        val server: HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val base = "http://127.0.0.1:${server.address.port}"
        val requests: MutableList<String> = Collections.synchronizedList(mutableListOf())

        /** What the authorization page answers: approve, deny, or leave the user staring at it. */
        @Volatile var decision = "approve"
        @Volatile var issuedCode = "code-1"
        @Volatile var accessToken = "tok-1"

        init {
            server.createContext("/") { exchange ->
                val path = exchange.requestURI.path
                requests += "${exchange.requestMethod} $path"
                when {
                    path == "/mcp" -> mcp(exchange)
                    path == "/.well-known/oauth-protected-resource/mcp" ->
                        exchange.json(200, """{"resource":"$base/mcp","authorization_servers":["$base"]}""")
                    path == "/.well-known/oauth-authorization-server" -> exchange.json(
                        200,
                        """{"issuer":"$base","authorization_endpoint":"$base/authorize","token_endpoint":"$base/token","registration_endpoint":"$base/register"}""",
                    )
                    path == "/register" -> exchange.json(201, """{"client_id":"client-7"}""")
                    path == "/authorize" -> authorize(exchange)
                    path == "/token" -> token(exchange)
                    else -> exchange.json(404, """{"error":"not_found"}""")
                }
            }
            server.start()
        }

        private fun authorize(exchange: HttpExchange) {
            val query = params(exchange.requestURI.rawQuery)
            val redirect = query.getValue("redirect_uri")
            val state = query["state"].orEmpty()
            when (decision) {
                "approve" -> exchange.redirect("$redirect?code=$issuedCode&state=$state")
                "deny" -> exchange.redirect("$redirect?error=access_denied&state=$state")
                else -> exchange.json(200, """{"page":"enter the pairing code"}""")
            }
        }

        private fun token(exchange: HttpExchange) {
            val form = params(exchange.requestBody.readBytes().decodeToString())
            if (form["grant_type"] == "authorization_code" && form["code"] == issuedCode && !form["code_verifier"].isNullOrEmpty()) {
                exchange.json(200, """{"access_token":"$accessToken","token_type":"Bearer","expires_in":3600,"refresh_token":"ref-1"}""")
            } else {
                exchange.json(400, """{"error":"invalid_grant"}""")
            }
        }

        private fun mcp(exchange: HttpExchange) {
            if (exchange.requestHeaders.getFirst("Authorization") != "Bearer $accessToken") {
                exchange.responseHeaders.add("WWW-Authenticate", """Bearer resource_metadata="$base/.well-known/oauth-protected-resource/mcp"""")
                exchange.json(401, """{"error":"unauthorized"}""")
                return
            }
            val body = exchange.requestBody.readBytes().decodeToString()
            val id = Regex(""""id"\s*:\s*(\d+)""").find(body)?.groupValues?.get(1) ?: "0"
            when {
                "\"notifications/initialized\"" in body -> exchange.json(202, "")
                "\"initialize\"" in body -> exchange.json(
                    200,
                    """{"jsonrpc":"2.0","id":$id,"result":{"protocolVersion":"2025-06-18","capabilities":{"tools":{}},"serverInfo":{"name":"fixture","version":"1"}}}""",
                )
                "\"tools/list\"" in body -> exchange.json(
                    200,
                    """{"jsonrpc":"2.0","id":$id,"result":{"tools":[{"name":"echo","description":"Echo text","inputSchema":{"type":"object"}}]}}""",
                )
                else -> exchange.json(200, """{"jsonrpc":"2.0","id":$id,"error":{"code":-32601,"message":"Method not found"}}""")
            }
        }

        private fun params(raw: String?): Map<String, String> = raw.orEmpty().split('&').filter { '=' in it }.associate {
            URLDecoder.decode(it.substringBefore('='), Charsets.UTF_8) to URLDecoder.decode(it.substringAfter('='), Charsets.UTF_8)
        }

        private fun HttpExchange.redirect(location: String) {
            responseHeaders.add("Location", location)
            sendResponseHeaders(302, -1)
            close()
        }

        private fun HttpExchange.json(status: Int, json: String) {
            val bytes = json.encodeToByteArray()
            responseHeaders.add("Content-Type", "application/json")
            sendResponseHeaders(status, if (bytes.isEmpty()) -1 else bytes.size.toLong())
            responseBody.use { if (bytes.isNotEmpty()) it.write(bytes) }
        }
    }

    private val fixture = Fixture()
    private val directory = Files.createTempDirectory("kira-signin").toFile()

    /** What the browser showed after the redirect, and how many times Kira opened it. */
    private val shownPages: MutableList<String> = Collections.synchronizedList(mutableListOf())
    private val openedUrls: MutableList<String> = Collections.synchronizedList(mutableListOf())

    /** Plays the user's browser: follows the authorization redirect to Kira's loopback port, as a real browser does. */
    private val browser = DesktopOAuthBrowser { url ->
        openedUrls += url
        thread(isDaemon = true) {
            val http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).build()
            runCatching {
                val shown = http.send(HttpRequest.newBuilder(URI(url)).GET().build(), HttpResponse.BodyHandlers.ofString())
                shownPages += shown.body()
            }
        }
        true
    }

    @AfterTest fun stop() = fixture.server.stop(0)

    private fun flowTest(body: suspend (CoroutineScope) -> Unit) = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            withTimeout(60_000) { body(scope) }
        } finally {
            scope.cancel()
        }
    }

    @Test fun anMcpServerThatAsksForOAuthIsAddedThroughTheBrowser() = flowTest { scope ->
        val secrets = InMemorySecretStore()
        val kira = isolatedKira(testPlatform(directory, secrets, oauthBrowser = browser))
        val controller = KiraAppController(kira.koin, scope)
        val rt = assertNotNull(controller.start())

        controller.openMcpConnect()
        assertEquals(McpConnectUi(), controller.ui.value.mcpConnect)
        controller.connectMcpServer(McpConnectInput("Fixture tools", "${fixture.base}/mcp", token = ""), donePage = "Connected. Back to Kira.")
        controller.ui.first { it.mcpConnect == null }

        val server = rt.store.mcp.listServers().single()
        assertEquals("Fixture tools", server.label)
        assertEquals("${fixture.base}/mcp", server.endpoint)
        assertEquals("oauth", server.auth_kind)
        assertEquals("tok-1", secrets.get(SecretRef(assertNotNull(server.secret_ref)))?.decodeToString(), "the token is kept in the secret store")
        assertNull(secrets.get(SecretRef("mcp/probe")), "the probe secret is gone")
        assertEquals(listOf("echo"), rt.store.mcp.listTools(server.id).map { it.tool_name }, "tools were listed on connect")
        assertEquals(listOf("Connected. Back to Kira."), shownPages.toList(), "the browser landed on Kira's loopback page")
        assertEquals(1, openedUrls.size)
        assertTrue(openedUrls.single().startsWith("${fixture.base}/authorize?"))
        assertTrue("code_challenge_method=S256" in openedUrls.single(), "PKCE S256")
        // The sign-in's temporary allowances are gone; the saved server stays allowed for MCP only.
        val mcpEntries = rt.policy.destinations.value.filter { EgressPurpose.MCP in it.purposes }
        assertEquals(listOf("Fixture tools"), mcpEntries.map { it.label })

        // The server row offers Refresh tools; a refresh lists the tools again.
        controller.refreshAll()
        assertEquals(listOf("echo"), controller.ui.value.mcp.servers.single().tools.map { it.name })
    }

    @Test fun aRefusedSignInIsExplainedAndNothingIsSaved() = flowTest { scope ->
        fixture.decision = "deny"
        val secrets = InMemorySecretStore()
        val kira = isolatedKira(testPlatform(directory, secrets, oauthBrowser = browser))
        val controller = KiraAppController(kira.koin, scope)
        val rt = assertNotNull(controller.start())

        controller.openMcpConnect()
        controller.connectMcpServer(McpConnectInput("", "${fixture.base}/mcp", ""), donePage = "done")
        val state = controller.ui.first { it.mcpConnect?.busy == false }.mcpConnect
        assertEquals(McpConnectUi(problem = McpConnectProblem.DENIED), state)
        assertTrue(rt.store.mcp.listServers().isEmpty())
        assertNull(secrets.get(SecretRef("mcp/probe")))
    }

    @Test fun aWrongTokenIsRefusedWithoutOpeningTheBrowser() = flowTest { scope ->
        val kira = isolatedKira(testPlatform(directory, InMemorySecretStore(), oauthBrowser = browser))
        val controller = KiraAppController(kira.koin, scope)
        val rt = assertNotNull(controller.start())

        controller.openMcpConnect()
        controller.connectMcpServer(McpConnectInput("", "${fixture.base}/mcp", "not-the-token"), donePage = "done")
        assertEquals(McpConnectProblem.DENIED, controller.ui.first { it.mcpConnect?.busy == false }.mcpConnect?.problem)
        assertTrue(openedUrls.isEmpty(), "a refused token is not swapped for a browser sign-in")
        assertTrue(rt.store.mcp.listServers().isEmpty())
    }

    @Test fun aServerGivenTheRightTokenIsAddedWithoutTheBrowser() = flowTest { scope ->
        val secrets = InMemorySecretStore()
        val kira = isolatedKira(testPlatform(directory, secrets, oauthBrowser = browser))
        val controller = KiraAppController(kira.koin, scope)
        val rt = assertNotNull(controller.start())

        controller.openMcpConnect()
        controller.connectMcpServer(McpConnectInput("With token", "${fixture.base}/mcp", "tok-1"), donePage = "done")
        controller.ui.first { it.mcpConnect == null }
        val server = rt.store.mcp.listServers().single()
        assertEquals("header", server.auth_kind)
        assertTrue(openedUrls.isEmpty())
    }

    @Test fun addressesKiraCannotUseAreExplained() = flowTest { scope ->
        val kira = isolatedKira(testPlatform(directory, InMemorySecretStore(), oauthBrowser = browser))
        val controller = KiraAppController(kira.koin, scope)
        assertNotNull(controller.start())

        suspend fun problemFor(address: String): McpConnectProblem? {
            controller.openMcpConnect()
            controller.connectMcpServer(McpConnectInput("", address, ""), donePage = "done")
            return controller.ui.first { it.mcpConnect?.busy == false }.mcpConnect?.problem.also { controller.dismissMcpConnect() }
        }
        assertEquals(McpConnectProblem.NEEDS_HTTPS, problemFor("http://tools.example.com/mcp"))
        assertEquals(McpConnectProblem.INVALID_URL, problemFor("ftp://tools.example.com"))
        assertEquals(McpConnectProblem.INVALID_URL, problemFor("not an address"))
    }

    @Test fun cancellingWhileTheBrowserIsOpenStopsAndLeavesNothingBehind() = flowTest { scope ->
        fixture.decision = "wait"
        val secrets = InMemorySecretStore()
        val kira = isolatedKira(testPlatform(directory, secrets, oauthBrowser = browser))
        val controller = KiraAppController(kira.koin, scope)
        val rt = assertNotNull(controller.start())

        controller.openMcpConnect()
        controller.connectMcpServer(McpConnectInput("", "${fixture.base}/mcp", ""), donePage = "done")
        withTimeout(10_000) { while (openedUrls.isEmpty()) delay(20) }
        assertTrue(assertNotNull(controller.ui.value.mcpConnect).busy)
        controller.cancelMcpConnect()
        val state = withTimeout(3_000) { controller.ui.first { it.mcpConnect?.busy == false } }.mcpConnect
        assertEquals(McpConnectUi(problem = McpConnectProblem.CANCELLED), state)
        assertTrue(rt.store.mcp.listServers().isEmpty())
        assertNull(secrets.get(SecretRef("mcp/probe")))
        assertTrue(rt.policy.destinations.value.none { EgressPurpose.MCP in it.purposes }, "the setup allowance is withdrawn")
    }

    @Test fun anOAuthServerThatIsNotT3CodeIsNotPairedAsAMachine() = flowTest { scope ->
        val secrets = InMemorySecretStore()
        val kira = isolatedKira(testPlatform(directory, secrets, oauthBrowser = browser))
        val controller = KiraAppController(kira.koin, scope)
        val rt = assertNotNull(controller.start())

        controller.openMachinePairing()
        controller.pairMachine(MachinePairingInput("Box", fixture.base, MachineAccess.SUPERVISED, false), donePage = "Paired.")
        val state = controller.ui.first { it.machinePairing?.busy == false }.machinePairing
        assertEquals(MachinePairingProblem.NOT_T3, state?.problem, "signed in, but the server has no T3 environment")
        assertTrue(rt.store.t3.listMachines().isEmpty())
        assertNull(secrets.get(SecretRef("t3/pairing")), "the probe token is deleted")
        assertTrue(rt.policy.destinations.value.none { EgressPurpose.T3 in it.purposes }, "the pairing allowance is withdrawn")
        assertTrue("POST /token" in fixture.requests, "the sign-in itself completed")
        controller.dismissMachinePairing()
        assertNull(controller.ui.value.machinePairing)
    }

    @Test fun withoutABrowserPairingSaysSo() = flowTest { scope ->
        val kira = isolatedKira(testPlatform(directory, InMemorySecretStore()))
        val controller = KiraAppController(kira.koin, scope)
        assertNotNull(controller.start())

        controller.openMachinePairing()
        controller.pairMachine(MachinePairingInput("", fixture.base, MachineAccess.READ_ONLY, false), donePage = "Paired.")
        assertEquals(
            MachinePairingProblem.BROWSER_UNAVAILABLE,
            controller.ui.first { it.machinePairing?.busy == false }.machinePairing?.problem,
        )
    }
}
