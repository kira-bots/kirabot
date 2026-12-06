package dev.kira.app

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import dev.kira.app.di.isolatedKira
import dev.kira.core.testing.InMemorySecretStore
import dev.kira.platform.oauth.DesktopOAuthBrowser
import dev.kira.platform.oauth.HttpsCallbackConfig
import dev.kira.platform.oauth.HttpsCallbackDelivery
import dev.kira.platform.oauth.HttpsCallbackRouter
import dev.kira.platform.oauth.LoopbackRedirect
import dev.kira.platform.oauth.OAuthBrowser
import dev.kira.ui.machines.MachineAccess
import dev.kira.ui.machines.MachinePairingInput
import dev.kira.ui.machines.MachinePairingProblem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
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
import kotlin.test.assertTrue

/**
 * Verifies the mobile claimed-HTTPS OAuth callback variant end to end through [T3PairingFlow] and
 * [LoopbackOAuthSignIn], and validates the Android/iOS host declarations against the `.well-known`
 * association templates in CI (#106).
 */
class MobileHttpsCallbackTest {
    private class OAuthT3Fixture {
        val server: HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val base = "http://127.0.0.1:${server.address.port}"
        val registeredRedirectUris: MutableList<String> = Collections.synchronizedList(mutableListOf())
        val exchangedRedirectUris: MutableList<String> = Collections.synchronizedList(mutableListOf())
        @Volatile var tamperedState: String? = null

        init {
            server.createContext("/") { exchange ->
                when (exchange.requestURI.path) {
                    "/mcp" -> mcp(exchange)
                    "/.well-known/oauth-protected-resource/mcp" ->
                        exchange.json(200, """{"resource":"$base/mcp","authorization_servers":["$base"]}""")
                    "/.well-known/oauth-authorization-server" -> exchange.json(
                        200,
                        """{"issuer":"$base","authorization_endpoint":"$base/authorize","token_endpoint":"$base/token","registration_endpoint":"$base/register"}""",
                    )
                    "/register" -> {
                        val body = Json.parseToJsonElement(exchange.requestBody.readBytes().decodeToString()).jsonObject
                        body["redirect_uris"]?.jsonArray?.forEach { registeredRedirectUris += it.jsonPrimitive.content }
                        exchange.json(201, """{"client_id":"mobile-client-1"}""")
                    }
                    "/authorize" -> {
                        val q = params(exchange.requestURI.rawQuery)
                        val redirect = q.getValue("redirect_uri")
                        val state = tamperedState ?: q["state"].orEmpty()
                        exchange.redirect("$redirect?code=https-code-1&state=$state")
                    }
                    "/token" -> {
                        val form = params(exchange.requestBody.readBytes().decodeToString())
                        form["redirect_uri"]?.let { exchangedRedirectUris += it }
                        if (form["grant_type"] == "authorization_code" && form["code"] == "https-code-1" && !form["code_verifier"].isNullOrEmpty()) {
                            exchange.json(200, """{"access_token":"tok-mobile-1","token_type":"Bearer","expires_in":3600}""")
                        } else {
                            exchange.json(400, """{"error":"invalid_grant"}""")
                        }
                    }
                    else -> exchange.json(404, """{"error":"not_found"}""")
                }
            }
            server.start()
        }

        private fun mcp(exchange: HttpExchange) {
            if (exchange.requestHeaders.getFirst("Authorization") != "Bearer tok-mobile-1") {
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
                    """{"jsonrpc":"2.0","id":$id,"result":{"protocolVersion":"2025-11-25","capabilities":{"tools":{}},"serverInfo":{"name":"t3","version":"0.1.13"}}}""",
                )
                "t3_environment_read" in body -> exchange.json(
                    200,
                    """{"jsonrpc":"2.0","id":$id,"result":{"content":[{"type":"text","text":"{\"environmentId\":\"env-mobile-1\",\"label\":\"Dev Mac\",\"serverVersion\":\"0.1.13\"}"}]}}""",
                )
                "t3_project_list" in body -> exchange.json(
                    200,
                    """{"jsonrpc":"2.0","id":$id,"result":{"content":[{"type":"text","text":"{\"projects\":[]}"}]}}""",
                )
                else -> exchange.json(
                    200,
                    """{"jsonrpc":"2.0","id":$id,"result":{"content":[{"type":"text","text":"{\"threads\":[]}"}]}}""",
                )
            }
        }

        fun close() = server.stop(0)

        private fun HttpExchange.json(status: Int, body: String) {
            val bytes = body.encodeToByteArray()
            responseHeaders.add("Content-Type", "application/json")
            sendResponseHeaders(status, if (bytes.isEmpty()) -1 else bytes.size.toLong())
            responseBody.use { if (bytes.isNotEmpty()) it.write(bytes) }
        }

        private fun HttpExchange.redirect(location: String) {
            responseHeaders.add("Location", location)
            sendResponseHeaders(302, -1)
            close()
        }

        private fun params(raw: String?): Map<String, String> =
            raw.orEmpty().split('&').filter { '=' in it }.associate { pair ->
                URLDecoder.decode(pair.substringBefore('='), Charsets.UTF_8) to
                    URLDecoder.decode(pair.substringAfter('=', ""), Charsets.UTF_8)
            }
    }

    private val fixture = OAuthT3Fixture()
    private val http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build()
    private val dir = Files.createTempDirectory("kira-mobile-https-cb").toFile()

    @AfterTest fun tearDown() {
        fixture.close()
        dir.deleteRecursively()
    }

    private fun flowTest(body: suspend (CoroutineScope) -> Unit) = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            withTimeout(60_000) { body(scope) }
        } finally {
            scope.cancel()
        }
    }

    @Test fun t3PairingUsesClaimedHttpsCallbackAndRefusesSpoofedAndReplayedCallbacks() = flowTest { scope ->
        val router = HttpsCallbackRouter(HttpsCallbackConfig("links.example.test"))
        var spoofedAccepted: Boolean? = null
        var replayAccepted: Boolean? = null

        val mobileBrowser = object : OAuthBrowser {
            override suspend fun openLoopback(path: String): LoopbackRedirect? =
                error("loopback must not be used when claimed-HTTPS callback is configured")

            override suspend fun openHttpsCallback(path: String): LoopbackRedirect? =
                router.openSession(
                    path = path,
                    launchBrowser = { authUrl ->
                        thread(isDaemon = true, name = "mobile-browser-sim") {
                            val resp = http.send(
                                HttpRequest.newBuilder(URI.create(authUrl)).GET().build(),
                                HttpResponse.BodyHandlers.discarding(),
                            )
                            val location = resp.headers().firstValue("location").orElseThrow()
                            // First attempt: spoofed host must be refused and must not disrupt the pending session.
                            spoofedAccepted = router.deliver(location.replace("links.example.test", "evil.example.test")) is HttpsCallbackDelivery.Delivered
                            // Second attempt: genuine claimed-HTTPS Universal/App Link delivers the code.
                            assertEquals(HttpsCallbackDelivery.Delivered(T3PairingFlow.CALLBACK_PATH), router.deliver(location))
                            // Third attempt: replaying the same callback must be refused.
                            replayAccepted = router.deliver(location) is HttpsCallbackDelivery.Delivered
                        }
                        true
                    },
                )

            override fun handleHttpsCallback(url: String): Boolean =
                router.deliver(url) is HttpsCallbackDelivery.Delivered
        }

        val koinApp = isolatedKira(testPlatform(dir, InMemorySecretStore(), oauthBrowser = mobileBrowser))
        val controller = KiraAppController(koinApp.koin, scope)
        val rt = assertNotNull(controller.start())
        try {
            controller.openMachinePairing()
            controller.pairMachine(
                MachinePairingInput(
                    name = "Work Mac",
                    address = fixture.base,
                    access = MachineAccess.SUPERVISED,
                    fullAccessConfirmed = false,
                ),
                donePage = "Paired.",
            )
            controller.ui.first { it.machinePairing == null }
            assertEquals(listOf("https://links.example.test/kira/t3/callback"), fixture.registeredRedirectUris)
            assertEquals(listOf("https://links.example.test/kira/t3/callback"), fixture.exchangedRedirectUris)
            assertEquals(false, spoofedAccepted)
            assertEquals(false, replayAccepted)
            assertEquals(1, rt.store.t3.listMachines().size)
            assertEquals("Work Mac", rt.store.t3.listMachines().single().label)
        } finally {
            rt.store.close()
            koinApp.close()
        }
    }

    @Test fun claimedHttpsCallbackWithTamperedStateIsDenied() = flowTest { scope ->
        fixture.tamperedState = "forged-state"
        val router = HttpsCallbackRouter(HttpsCallbackConfig("links.example.test"))
        val mobileBrowser = object : OAuthBrowser {
            override suspend fun openLoopback(path: String): LoopbackRedirect? = null
            override suspend fun openHttpsCallback(path: String): LoopbackRedirect? =
                router.openSession(
                    path = path,
                    launchBrowser = { authUrl ->
                        thread(isDaemon = true, name = "mobile-browser-tampered") {
                            val resp = http.send(
                                HttpRequest.newBuilder(URI.create(authUrl)).GET().build(),
                                HttpResponse.BodyHandlers.discarding(),
                            )
                            val location = resp.headers().firstValue("location").orElseThrow()
                            router.deliver(location)
                        }
                        true
                    },
                )
        }

        val koinApp = isolatedKira(testPlatform(dir, InMemorySecretStore(), oauthBrowser = mobileBrowser))
        val controller = KiraAppController(koinApp.koin, scope)
        val rt = assertNotNull(controller.start())
        try {
            controller.openMachinePairing()
            controller.pairMachine(
                MachinePairingInput(
                    name = "Work Mac",
                    address = fixture.base,
                    access = MachineAccess.SUPERVISED,
                    fullAccessConfirmed = false,
                ),
                donePage = "Paired.",
            )
            val problem = controller.ui.first { it.machinePairing?.busy == false }.machinePairing?.problem
            assertEquals(MachinePairingProblem.DENIED, problem)
            assertTrue(rt.store.t3.listMachines().isEmpty(), "denied pairing stores no machine")
        } finally {
            rt.store.close()
            koinApp.close()
        }
    }

    @Test fun unconfiguredHttpsHostFallsBackToLoopbackRedirect() = flowTest { scope ->
        val loopbackFallback = DesktopOAuthBrowser { authUrl ->
            thread(isDaemon = true, name = "loopback-fallback-sim") {
                val resp = http.send(
                    HttpRequest.newBuilder(URI.create(authUrl)).GET().build(),
                    HttpResponse.BodyHandlers.discarding(),
                )
                val location = resp.headers().firstValue("location").orElseThrow()
                http.send(HttpRequest.newBuilder(URI.create(location)).GET().build(), HttpResponse.BodyHandlers.discarding())
            }
            true
        }
        val koinApp = isolatedKira(testPlatform(dir, InMemorySecretStore(), oauthBrowser = loopbackFallback))
        val controller = KiraAppController(koinApp.koin, scope)
        val rt = assertNotNull(controller.start())
        try {
            controller.openMachinePairing()
            controller.pairMachine(
                MachinePairingInput(
                    name = "Fallback Mac",
                    address = fixture.base,
                    access = MachineAccess.SUPERVISED,
                    fullAccessConfirmed = false,
                ),
                donePage = "Paired.",
            )
            controller.ui.first { it.machinePairing == null }
            assertTrue(fixture.registeredRedirectUris.single().startsWith("http://127.0.0.1:"))
            assertTrue(fixture.registeredRedirectUris.single().endsWith(T3PairingFlow.CALLBACK_PATH))
        } finally {
            rt.store.close()
            koinApp.close()
        }
    }

    @Test fun mobileDeclarationsMatchWellKnownAssociationTemplates() {
        val root = repoRoot()
        val manifest = File(root, "app/android/src/main/AndroidManifest.xml").readText()
        val androidGradle = File(root, "app/android/build.gradle.kts").readText()
        val iosProject = File(root, "app/ios/project.yml").readText()
        val iosApp = File(root, "app/ios/Kira/KiraIOSApp.swift").readText()
        val assetLinks = Json.parseToJsonElement(File(root, "docs/dev/well-known/assetlinks.json").readText()).jsonArray
        val aasa = Json.parseToJsonElement(File(root, "docs/dev/well-known/apple-app-site-association").readText()).jsonObject

        // Android manifest & Gradle placeholder declarations
        assertTrue("""android:autoVerify="true"""" in manifest, "Android App Link must set autoVerify=true")
        assertTrue("android.intent.action.VIEW" in manifest)
        assertTrue("android.intent.category.BROWSABLE" in manifest)
        assertTrue("""android:scheme="https"""" in manifest)
        assertTrue("""android:host="${'$'}{kiraOAuthCallbackHost}"""" in manifest)
        assertTrue("""android:name="dev.kira.oauth.CALLBACK_HOST"""" in manifest)
        assertTrue("""android:path="${T3PairingFlow.CALLBACK_PATH}"""" in manifest)
        assertTrue("""android:path="${McpConnectFlow.CALLBACK_PATH}"""" in manifest)
        assertTrue("kiraOAuthCallbackHost" in androidGradle)
        assertTrue(HttpsCallbackConfig.PLACEHOLDER_HOST in androidGradle)

        // Android Digital Asset Links template
        val entry = assetLinks.single().jsonObject
        assertTrue(
            entry["relation"]!!.jsonArray.any { it.jsonPrimitive.content == "delegate_permission/common.handle_all_urls" },
        )
        val target = entry["target"]!!.jsonObject
        assertEquals("android_app", target["namespace"]?.jsonPrimitive?.content)
        assertEquals("dev.kira.app", target["package_name"]?.jsonPrimitive?.content)
        assertTrue(target["sha256_cert_fingerprints"]!!.jsonArray.isNotEmpty())

        // iOS Apple App Site Association template
        val detail = aasa["applinks"]!!.jsonObject["details"]!!.jsonArray.single().jsonObject
        val appIds = detail["appIDs"]!!.jsonArray.map { it.jsonPrimitive.content }
        assertTrue(appIds.any { it.endsWith(".dev.kira.app") })
        val aasaPaths = detail["components"]!!.jsonArray.mapNotNull { it.jsonObject["/"]?.jsonPrimitive?.content }.toSet()
        assertEquals(HttpsCallbackConfig.DEFAULT_PATHS, aasaPaths)
        assertTrue(T3PairingFlow.CALLBACK_PATH in aasaPaths)
        assertTrue(McpConnectFlow.CALLBACK_PATH in aasaPaths)

        // iOS host project.yml & SwiftUI Universal Link wiring
        assertTrue("KIRA_OAUTH_CALLBACK_HOST: ${HttpsCallbackConfig.PLACEHOLDER_HOST}" in iosProject)
        assertTrue("KiraOAuthCallbackHost:" in iosProject)
        assertTrue("com.apple.developer.associated-domains:" in iosProject)
        assertTrue("applinks:$(KIRA_OAUTH_CALLBACK_HOST)" in iosProject)
        assertTrue("NSUserActivityTypeBrowsingWeb" in iosApp)
        assertTrue("handleOAuthCallbackUrl" in iosApp)
    }

    private fun repoRoot(): File {
        var dir = File(System.getProperty("user.dir")).canonicalFile
        while (dir.parentFile != null && !File(dir, "settings.gradle.kts").isFile) {
            dir = dir.parentFile
        }
        assertTrue(File(dir, "settings.gradle.kts").isFile, "could not locate repo root from ${System.getProperty("user.dir")}")
        return dir
    }
}
