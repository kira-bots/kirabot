package dev.kira.domain.orchestrator

import dev.kira.browser.core.BrowserAgentStatus

import dev.kira.browser.core.BrowserTarget

import dev.kira.browser.core.BrowserAction

import dev.kira.core.model.KiraError
import dev.kira.core.model.Outcome
import dev.kira.domain.tools.daemon.DaemonBridgePort
import dev.kira.domain.tools.daemon.DaemonEventRecord
import dev.kira.domain.tools.daemon.DaemonHostInfo
import dev.kira.domain.tools.daemon.DaemonOtaRequest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DaemonBrowserAdapterTest {
    private class FakeDaemonBridge(
        override val supported: Boolean = true,
        private val handler: (String, String, JsonObject) -> Outcome<JsonObject>,
    ) : DaemonBridgePort {
        val calls = mutableListOf<Triple<String, String, JsonObject>>()

        override suspend fun health(daemonId: String): Outcome<DaemonHostInfo> =
            Outcome.Failure(KiraError.Unknown("unused"))

        override suspend fun callRpc(daemonId: String, method: String, params: JsonObject): Outcome<JsonObject> {
            calls += Triple(daemonId, method, params)
            return handler(daemonId, method, params)
        }

        override suspend fun pollEvents(daemonId: String, afterSeq: Long, limit: Int): Outcome<List<DaemonEventRecord>> =
            Outcome.Success(emptyList())

        override suspend fun requestOtaUpdate(daemonId: String, request: DaemonOtaRequest): Outcome<String> =
            Outcome.Success("ok")
    }

    private class FakePhoneBrowser(override val supported: Boolean = true) : BrowserSessionPort {
        private val _session = MutableStateFlow<BrowserSessionState?>(null)
        override val session: StateFlow<BrowserSessionState?> = _session.asStateFlow()
        val openedUrls = mutableListOf<String>()
        var interactiveTakenControl: Boolean? = null

        override suspend fun open(url: String, incognito: Boolean, target: BrowserTarget): Outcome<BrowserPageSnapshot> {
            openedUrls += url
            _session.value = BrowserSessionState(
                url = url,
                domain = "phone.example.com",
                title = "Phone",
                target = BrowserTarget.PHONE,
                incognito = incognito,
            )
            return Outcome.Success(sampleSnapshot(url))
        }

        override suspend fun snapshot(maxElements: Int): Outcome<BrowserPageSnapshot> =
            Outcome.Success(sampleSnapshot(_session.value?.url ?: "https://phone.example.com"))

        override suspend fun act(action: BrowserAction): Outcome<BrowserPageSnapshot> = snapshot()

        override suspend fun screenshot(highlightRef: String?): Outcome<BrowserScreenshot> =
            Outcome.Success(BrowserScreenshot("image/jpeg", byteArrayOf(1, 2, 3), 390, 844))

        override suspend fun navigateBack(): Outcome<BrowserPageSnapshot> = snapshot()

        override suspend fun close() {
            _session.value = null
        }

        override fun presentInteractive(userTakeControl: Boolean) {
            interactiveTakenControl = userTakeControl
            _session.value = _session.value?.copy(sheetOpen = true, userHasControl = userTakeControl)
        }

        override fun dismissInteractive() {
            _session.value = _session.value?.copy(sheetOpen = false)
        }

        override fun setUserControl(active: Boolean) {
            _session.value = _session.value?.copy(userHasControl = active)
        }

        override suspend fun clearPersistentSessionData(): Outcome<Unit> = Outcome.Success(Unit)

        override suspend fun exportSessionForSync(domainOverride: String?): Outcome<ExportedBrowserSession> =
            Outcome.Success(
                ExportedBrowserSession(
                    url = "https://x.com/notifications",
                    domain = domainOverride ?: "x.com",
                    cookies = listOf(
                        ExportedBrowserCookie(
                            name = "auth_token",
                            value = "redacted-test-cookie",
                            domain = ".x.com",
                            httpOnly = true,
                            secure = true,
                        ),
                    ),
                    localStorage = mapOf("theme" to "dark"),
                ),
            )
    }

    private fun sampleSnapshotJson(url: String = "https://shop.example.com/checkout"): JsonObject = buildJsonObject {
        put("status", "ok")
        put(
            "snapshot",
            buildJsonObject {
                put("snapshotId", "snap_1")
                put("url", url)
                put("title", "Checkout")
                put("domain", "shop.example.com")
                put(
                    "elements",
                    buildJsonArray {
                        add(
                            buildJsonObject {
                                put("ref", "@e1")
                                put("role", "button")
                                put("tag", "button")
                                put("label", "Place Order")
                                put("irreversibleHint", true)
                            },
                        )
                    },
                )
                put("visibleTextExcerpt", "Total $49.00")
                put("truncated", false)
                put("hasPasswordField", false)
                put("hasPaymentField", false)
                put("scrollPercent", 0)
            },
        )
    }

    @Test fun delegatesBrowserRpcHandlesHitlEscalationAndEnforcesLlmBlindness() = runTest {
        val annotated = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0x01, 0x02)
        val bridge = FakeDaemonBridge { _, method, params ->
            when (method) {
                "browser.open" -> Outcome.Success(sampleSnapshotJson())
                "browser.act" -> {
                    val approved = params["approved"]?.toString() == "true"
                    if (!approved) {
                        Outcome.Success(
                            buildJsonObject {
                                put("status", "require_hitl")
                                put("summary", "Confirm Place Order")
                                put("matchedRule", "irreversible_verb:place order")
                                put("annotatedScreenshotBase64", Base64.encode(annotated))
                            },
                        )
                    } else {
                        Outcome.Success(sampleSnapshotJson("https://shop.example.com/receipt"))
                    }
                }
                "browser.takeover.start" -> Outcome.Success(
                    buildJsonObject {
                        put("active", true)
                        put("viewportWidth", 390)
                        put("viewportHeight", 844)
                    },
                )
                "browser.takeover.input" -> Outcome.Success(buildJsonObject { put("ok", true); put("passwordFocused", true) })
                "browser.takeover.stop" -> Outcome.Success(buildJsonObject { put("active", false) })
                "browser.clear_profile" -> Outcome.Success(buildJsonObject { put("shredded", true) })
                else -> Outcome.Success(sampleSnapshotJson())
            }
        }

        val adapter = DaemonBrowserAdapter(
            daemonBridge = bridge,
            daemonIdProvider = { "daemon-vps-1" },
            spaceIdProvider = { "space-work" },
            profileIdProvider = { "prof-main" },
        )

        // 1. Open delegates to browser.open with spaceId/profileId
        val opened = adapter.open("https://shop.example.com/checkout")
        assertIs<Outcome.Success<BrowserPageSnapshot>>(opened)
        assertEquals("snap_1", opened.value.snapshotId)
        assertEquals(BrowserTarget.DAEMON, adapter.session.value?.target)
        assertEquals("daemon-vps-1", adapter.session.value?.daemonId)

        // 2. Irreversible click escalates to pendingHitl with red-box JPEG
        val click = BrowserAction.Click("snap_1", "@e1")
        val hitlResult = adapter.act(click)
        assertIs<Outcome.Failure>(hitlResult)
        assertEquals(BrowserAgentStatus.WAITING_APPROVAL, adapter.session.value?.status)
        val pending = adapter.pendingHitl.value
        assertNotNull(pending)
        assertEquals("Confirm Place Order", pending.summary)
        assertContentEquals(annotated, pending.annotatedJpegBytes)

        // 3. Approved click succeeds and clears pendingHitl
        val approvedResult = adapter.actWithHitlApproval(click)
        assertIs<Outcome.Success<BrowserPageSnapshot>>(approvedResult)
        assertNull(adapter.pendingHitl.value)
        assertEquals("https://shop.example.com/receipt", approvedResult.value.url)

        // 4. Start takeover -> enforces TOTAL LLM blindness locally (zero daemon calls for snapshot/act/screenshot)
        val started = adapter.startTakeover()
        assertIs<Outcome.Success<RemoteTakeoverFrame>>(started)
        assertTrue(adapter.session.value?.userHasControl == true)
        val callsBeforeBlind = bridge.calls.size
        assertIs<Outcome.Failure>(adapter.snapshot())
        assertIs<Outcome.Failure>(adapter.act(BrowserAction.Scroll("down")))
        assertIs<Outcome.Failure>(adapter.screenshot())
        assertEquals(callsBeforeBlind, bridge.calls.size, "LLM must be blinded before calling daemon")

        // Human input still flows directly during takeover (including Arabic text)
        val tapRes = adapter.sendTap(120.0, 240.0)
        assertEquals(Outcome.Success(true), tapRes)
        assertIs<Outcome.Success<Unit>>(adapter.sendInsertText("مرحبا بالعالم"))

        // Stop takeover -> restores LLM access
        assertIs<Outcome.Success<Unit>>(adapter.stopTakeover())
        assertFalse(adapter.session.value?.userHasControl ?: true)
        assertIs<Outcome.Success<BrowserPageSnapshot>>(adapter.snapshot())

        // Crypto-shred clears profile
        assertIs<Outcome.Success<Unit>>(adapter.clearPersistentSessionData())
        assertNull(adapter.session.value)
    }

    @Test fun compositePortRoutesTargetsFallsBackOnAutoAndHandsOffPasskeyToPhone() = runTest {
        val phone = FakePhoneBrowser(supported = true)
        var daemonOnline = true
        val bridge = FakeDaemonBridge(supported = true) { _, _, _ ->
            if (daemonOnline) {
                Outcome.Success(sampleSnapshotJson("https://accounts.example.com/webauthn"))
            } else {
                Outcome.Failure(KiraError.Network("daemon offline"))
            }
        }
        val daemon = DaemonBrowserAdapter(bridge, daemonIdProvider = { "daemon-1" })
        val composite = CompositeBrowserSessionPort(phoneBrowser = phone, daemonBrowser = daemon)

        // AUTO prefers daemon for persistent session
        val r1 = composite.open("https://accounts.example.com/webauthn", incognito = false, target = BrowserTarget.AUTO)
        assertIs<Outcome.Success<BrowserPageSnapshot>>(r1)
        assertEquals(BrowserTarget.DAEMON, composite.activeTarget)

        // 1-tap "Continue on Phone (Tier 1)" hands off directly to phone browser in interactive mode
        val handoff = composite.continueOnPhone("https://accounts.example.com/webauthn")
        assertIs<Outcome.Success<BrowserPageSnapshot>>(handoff)
        assertEquals(BrowserTarget.PHONE, composite.activeTarget)
        assertEquals(true, phone.interactiveTakenControl)

        // AUTO with incognito uses phone directly
        val rIncognito = composite.open("https://example.org", incognito = true, target = BrowserTarget.AUTO)
        assertIs<Outcome.Success<BrowserPageSnapshot>>(rIncognito)
        assertEquals(BrowserTarget.PHONE, composite.activeTarget)

        // AUTO falls back seamlessly to phone when daemon is offline
        daemonOnline = false
        val rFallback = composite.open("https://news.example.com", incognito = false, target = BrowserTarget.AUTO)
        assertIs<Outcome.Success<BrowserPageSnapshot>>(rFallback)
        assertEquals(BrowserTarget.PHONE, composite.activeTarget)
        assertTrue("https://news.example.com" in phone.openedUrls)
    }

    @Test fun compositePortFallsBackOnDaemonInvalidRequestAndUnknownButBlocksSsrfFallback() = runTest {
        val phone = FakePhoneBrowser(supported = true)
        var nextError: KiraError = KiraError.InvalidRequest("unknown rpc method: browser.open")
        val bridge = FakeDaemonBridge(supported = true) { _, _, _ -> Outcome.Failure(nextError) }
        val daemon = DaemonBrowserAdapter(bridge, daemonIdProvider = { "daemon-unconfigured" })
        val composite = CompositeBrowserSessionPort(phoneBrowser = phone, daemonBrowser = daemon)

        // Unconfigured daemon returning InvalidRequest -> falls back seamlessly to phone WKWebView.
        assertIs<Outcome.Success<BrowserPageSnapshot>>(
            composite.open("https://www.google.com", incognito = false, target = BrowserTarget.AUTO),
        )
        assertEquals(BrowserTarget.PHONE, composite.activeTarget)

        // Daemon returning Unknown (e.g. missing Chrome/CDP binary) -> falls back seamlessly to phone.
        nextError = KiraError.Unknown("chromium binary not installed")
        assertIs<Outcome.Success<BrowserPageSnapshot>>(
            composite.open("https://example.org", incognito = false, target = BrowserTarget.AUTO),
        )
        assertEquals(BrowserTarget.PHONE, composite.activeTarget)

        // Security / SSRF policy denial MUST NOT bypass guard by falling back to phone.
        phone.openedUrls.clear()
        nextError = KiraError.Policy("Blocked URL (SSRF private IP): https://192.168.1.1/")
        val blocked = assertIs<Outcome.Failure>(
            composite.open("https://192.168.1.1/", incognito = false, target = BrowserTarget.AUTO),
        )
        assertIs<KiraError.Policy>(blocked.error)
        assertTrue(phone.openedUrls.isEmpty(), "SSRF policy denial must not fall back to phone browser")
    }

    @Test fun takeoverDefaultsToMobileViewportStopReleasesImmediatelyAndSyncSessionCallsDaemonRpc() = runTest {
        val phone = FakePhoneBrowser(supported = true)
        var failStop = true
        val bridge = FakeDaemonBridge(supported = true) { _, method, params ->
            when (method) {
                "browser.open" -> Outcome.Success(sampleSnapshotJson("https://x.com/notifications"))
                "browser.takeover.start" -> {
                    assertEquals("true", params["mobile"]?.toString())
                    Outcome.Success(
                        buildJsonObject {
                            put("active", true)
                            put("viewportWidth", 390)
                            put("viewportHeight", 844)
                            put("mobile", true)
                        },
                    )
                }
                "browser.takeover.stop" -> {
                    if (failStop) Outcome.Failure(KiraError.RateLimit(retryAfterMillis = 5_000L, detail = "HTTP 429"))
                    else Outcome.Success(buildJsonObject { put("active", false) })
                }
                "browser.sync_session" -> {
                    assertEquals("x.com", params["domain"]?.toString()?.trim('"'))
                    Outcome.Success(
                        buildJsonObject {
                            put("synced", true)
                            put("domain", "x.com")
                            put("cookiesApplied", 1)
                            put("localStorageApplied", 1)
                        },
                    )
                }
                else -> Outcome.Success(buildJsonObject { put("ok", true) })
            }
        }
        val daemon = DaemonBrowserAdapter(bridge, daemonIdProvider = { "daemon-1" })
        val composite = CompositeBrowserSessionPort(phoneBrowser = phone, daemonBrowser = daemon)

        assertIs<Outcome.Success<BrowserPageSnapshot>>(daemon.open("https://x.com/notifications"))
        val started = assertIs<Outcome.Success<RemoteTakeoverFrame>>(daemon.startTakeover()).value
        assertEquals(390, started.width)
        assertEquals(844, started.height)
        assertTrue(daemon.session.value?.userHasControl == true)

        // Even when daemon returns HTTP 429 on stopTakeover, local paused_user_control MUST clear immediately.
        assertIs<Outcome.Failure>(daemon.stopTakeover())
        assertFalse(daemon.session.value?.userHasControl ?: true, "userHasControl must clear immediately on hand-back")
        assertFalse(daemon.session.value?.sheetOpen ?: true)

        // Encrypted phone -> daemon cookie sync calls browser.sync_session and returns redacted counts.
        val synced = assertIs<Outcome.Success<BrowserSessionSyncResult>>(
            composite.syncPhoneSessionToDaemon("x.com"),
        ).value
        assertTrue(synced.synced)
        assertEquals("x.com", synced.domain)
        assertEquals(1, synced.cookiesApplied)
        assertEquals(1, synced.localStorageApplied)
    }

    @Test fun adoptDaemonSessionTracksActiveTargetFiveTakeoverCyclesSucceedAndSyncUsesExactSpaceId() = runTest {
        val phone = FakePhoneBrowser(supported = true)
        var lastSyncSpaceId: String? = null
        var startCount = 0
        var stopCount = 0
        val bridge = FakeDaemonBridge(supported = true) { _, method, params ->
            when (method) {
                "browser.takeover.start" -> {
                    startCount++
                    Outcome.Success(
                        buildJsonObject {
                            put("active", true)
                            put("viewportWidth", 390)
                            put("viewportHeight", 844)
                            put("mobile", true)
                            put("url", "https://x.com/notifications")
                            put("title", "Notifications / X")
                            put("frameBase64", "AQID")
                        },
                    )
                }
                "browser.takeover.frame" -> Outcome.Success(
                    buildJsonObject {
                        put("active", true)
                        put("width", 390)
                        put("height", 844)
                        put("url", "https://x.com/notifications")
                        put("title", "Notifications / X")
                        put("frameBase64", "AQID")
                        put("sessionId", startCount.toLong())
                    },
                )
                "browser.takeover.stop" -> {
                    stopCount++
                    Outcome.Success(buildJsonObject { put("active", false) })
                }
                "browser.sync_session" -> {
                    lastSyncSpaceId = params["spaceId"]?.toString()?.trim('"')
                    Outcome.Success(
                        buildJsonObject {
                            put("synced", true)
                            put("domain", "x.com")
                            put("cookiesApplied", 3)
                            put("verifiedInCdpJar", 3)
                            put("hasAuthCookies", true)
                            put("localStorageApplied", 2)
                            put(
                                "cookieNamesApplied",
                                kotlinx.serialization.json.buildJsonArray {
                                    add(
                                        buildJsonObject {
                                            put("name", "auth_token")
                                            put("domain", ".x.com")
                                            put("httpOnly", true)
                                            put("secure", true)
                                            put("sameSite", "None")
                                        },
                                    )
                                },
                            )
                        },
                    )
                }
                else -> Outcome.Success(buildJsonObject { put("ok", true) })
            }
        }
        val daemon = DaemonBrowserAdapter(
            daemonBridge = bridge,
            daemonIdProvider = { "node_other_primary" },
            spaceIdProvider = { "01SPACE_ACTIVE" },
        )
        val composite = CompositeBrowserSessionPort(phoneBrowser = phone, daemonBrowser = daemon)

        // Even if phone browser was previously used, adopting a daemon browser turn switches active target to DAEMON
        // and routes Take Control / Stop strictly to the adopted session's daemonId (`node_oblien`), not `node_other_primary`.
        assertIs<Outcome.Success<BrowserPageSnapshot>>(composite.open("https://x.com/home", target = BrowserTarget.PHONE))
        assertEquals(BrowserTarget.PHONE, composite.activeTarget)
        composite.adoptDaemonSession("node_oblien", "https://x.com/notifications", "Notifications / X", "chat_1")
        assertEquals(BrowserTarget.DAEMON, composite.activeTarget)
        assertEquals(BrowserTarget.DAEMON, composite.session.value?.target)
        assertEquals("node_oblien", composite.session.value?.daemonId)

        // 5 consecutive Take Control -> Frame -> Hand Back cycles succeed cleanly without hanging.
        repeat(5) { cycle ->
            val started = assertIs<Outcome.Success<RemoteTakeoverFrame>>(daemon.startTakeover()).value
            assertTrue(started.active, "cycle $cycle active")
            assertTrue(started.jpegBytes != null && started.jpegBytes!!.isNotEmpty(), "cycle $cycle immediate frame")
            assertTrue(daemon.session.value?.userHasControl == true, "cycle $cycle userHasControl")
            val frame = assertIs<Outcome.Success<RemoteTakeoverFrame>>(daemon.pollTakeoverFrame()).value
            assertTrue(frame.active, "cycle $cycle poll frame")
            assertIs<Outcome.Success<Unit>>(daemon.stopTakeover())
            assertFalse(daemon.session.value?.userHasControl ?: true, "cycle $cycle released")
        }
        assertEquals(5, startCount)
        assertEquals(5, stopCount)
        assertTrue(
            bridge.calls.filter { it.second.startsWith("browser.takeover.") }.all { it.first == "node_oblien" },
            "multi-daemon Take Control must route strictly to adopted session daemonId",
        )

        // Syncing cookies passes the explicit active spaceId (never mismatched "default") and decodes safe diagnostics.
        val synced = assertIs<Outcome.Success<BrowserSessionSyncResult>>(
            composite.syncPhoneSessionToDaemon("x.com", spaceIdOverride = "01MA4H29XZ9FC3XH442NPYEGKJ"),
        ).value
        assertEquals("01MA4H29XZ9FC3XH442NPYEGKJ", lastSyncSpaceId)
        assertEquals(3, synced.verifiedInCdpJar)
        assertTrue(synced.hasAuthCookies)
        assertEquals("auth_token", synced.cookieNamesApplied.single().name)
        assertTrue(synced.cookieNamesApplied.single().httpOnly)
    }

    companion object {
        private fun sampleSnapshot(url: String) = BrowserPageSnapshot(
            snapshotId = "phone_1",
            url = url,
            title = "Phone Page",
            domain = "phone.example.com",
            elements = emptyList(),
            visibleTextExcerpt = "",
        )
    }
}
