package dev.kira.domain.tools

import dev.kira.agent.tools.HtmlReadability
import dev.kira.agent.tools.SafeCalculator

import dev.kira.agent.tools.BackgroundTurnNotifyPolicy
import dev.kira.agent.tools.ChatSyncPolicy
import dev.kira.agent.tools.ExecutionDaemonCandidate
import dev.kira.agent.tools.ExecutionPlacementResolver
import dev.kira.agent.tools.ExecutionSyncSettings
import dev.kira.agent.tools.OfflineFallbackPolicy
import dev.kira.agent.tools.TurnExecutionMode
import dev.kira.agent.tools.TurnPlacementDecision
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class NativeToolHelpersTest {
    @Test fun safeCalculatorEvaluatesArithmeticAndRejectsInjection() {
        assertEquals(22.0, SafeCalculator.evaluate("2 + 4 * 5").getOrThrow())
        assertEquals(30.0, SafeCalculator.evaluate("(2 + 4) * 5").getOrThrow())
        assertEquals(8.0, SafeCalculator.evaluate("2 ^ 3").getOrThrow())
        assertEquals(-7.5, SafeCalculator.evaluate("-15 / 2").getOrThrow())
        assertTrue(SafeCalculator.evaluate("1 / 0").isFailure)
        assertTrue(SafeCalculator.evaluate("Runtime.getRuntime().exec('ls')").isFailure)
    }

    @Test fun htmlReadabilityStripsScriptsStylesAndExtractsTitleAndText() {
        val html = """
            <html><head><title>Kira &amp; Docs</title><style>body{color:red}</style></head>
            <body><script>alert('xss')</script><h1>Welcome</h1><p>Hello <b>world</b>!</p></body></html>
        """.trimIndent()
        val page = HtmlReadability.extract(html)
        assertEquals("Kira & Docs", page.title)
        assertTrue("Welcome" in page.text)
        assertTrue("Hello world !" in page.text || "Hello world!" in page.text)
        assertTrue("alert" !in page.text)
        assertTrue("color:red" !in page.text)
    }

    @Test fun executionPlacementResolverHonorsModesOverridesAndOfflineFallback() {
        val onlineDaemon = ExecutionDaemonCandidate(
            id = "node_1",
            label = "oblien",
            enabled = true,
            online = true,
            supportsTurnOffload = true,
            supportsChatDeltaSync = true,
        )
        val offlineDaemon = onlineDaemon.copy(id = "node_2", label = "home-vps", online = false)

        // 1. Auto (Workspace Daemon) picks online daemon & forwards sync/notify policy.
        val auto = ExecutionPlacementResolver.resolve(
            settings = ExecutionSyncSettings(
                mode = TurnExecutionMode.AUTO_DAEMON,
                chatSyncPolicy = ChatSyncPolicy.EPHEMERAL_OFFLOAD,
                notifyPolicy = BackgroundTurnNotifyPolicy.LONGER_THAN_N,
                notifyThresholdSeconds = 30,
            ),
            chatOverride = null,
            daemons = listOf(onlineDaemon),
            userText = "hi",
        )
        val daemonDec = assertIs<TurnPlacementDecision.Daemon>(auto)
        assertEquals("node_1", daemonDec.daemonId)
        assertTrue(daemonDec.ephemeral)
        assertEquals(BackgroundTurnNotifyPolicy.LONGER_THAN_N, daemonDec.notifyPolicy)
        assertEquals(30, daemonDec.notifyThresholdSeconds)

        // 2. Smart Offload keeps quick chitchat on-device, offloads browser/multi-step prompts to VPS.
        val smartQuick = ExecutionPlacementResolver.resolve(
            settings = ExecutionSyncSettings(mode = TurnExecutionMode.SMART_OFFLOAD),
            chatOverride = null,
            daemons = listOf(onlineDaemon),
            userText = "هاي",
        )
        assertIs<TurnPlacementDecision.OnDevice>(smartQuick)

        val smartHeavy = ExecutionPlacementResolver.resolve(
            settings = ExecutionSyncSettings(mode = TurnExecutionMode.SMART_OFFLOAD),
            chatOverride = null,
            daemons = listOf(onlineDaemon),
            userText = "افتح x.com وامسح اخر تويتتين",
        )
        assertIs<TurnPlacementDecision.Daemon>(smartHeavy)

        // 3. Per-chat override: "on_device" overrides global AUTO_DAEMON; "daemon:node_1" overrides ON_DEVICE_ONLY.
        val overrideDevice = ExecutionPlacementResolver.resolve(
            settings = ExecutionSyncSettings(mode = TurnExecutionMode.AUTO_DAEMON),
            chatOverride = ExecutionSyncSettings.CHAT_OVERRIDE_ON_DEVICE,
            daemons = listOf(onlineDaemon),
            userText = "audit the repo",
        )
        assertIs<TurnPlacementDecision.OnDevice>(overrideDevice)

        val overrideDaemon = ExecutionPlacementResolver.resolve(
            settings = ExecutionSyncSettings(mode = TurnExecutionMode.ON_DEVICE_ONLY),
            chatOverride = "daemon:node_1",
            daemons = listOf(onlineDaemon),
            userText = "hi",
        )
        assertIs<TurnPlacementDecision.Daemon>(overrideDaemon)

        // 4. Offline Fallback: WAIT_OR_ASK vs AUTO_PHONE.
        val waitRes = ExecutionPlacementResolver.resolve(
            settings = ExecutionSyncSettings(
                mode = TurnExecutionMode.AUTO_DAEMON,
                primaryDaemonId = "node_2",
                offlineFallback = OfflineFallbackPolicy.WAIT_OR_ASK,
            ),
            chatOverride = null,
            daemons = listOf(offlineDaemon),
            userText = "check server logs",
        )
        val wait = assertIs<TurnPlacementDecision.WaitOrAsk>(waitRes)
        assertEquals("home-vps", wait.daemonLabel)

        val autoPhoneRes = ExecutionPlacementResolver.resolve(
            settings = ExecutionSyncSettings(
                mode = TurnExecutionMode.AUTO_DAEMON,
                primaryDaemonId = "node_2",
                offlineFallback = OfflineFallbackPolicy.AUTO_PHONE,
            ),
            chatOverride = null,
            daemons = listOf(offlineDaemon),
            userText = "check server logs",
        )
        assertIs<TurnPlacementDecision.OnDevice>(autoPhoneRes)
        assertFalse(TurnExecutionMode.fromWire(null, hasPairedDaemons = false) == TurnExecutionMode.AUTO_DAEMON)
        assertEquals(TurnExecutionMode.AUTO_DAEMON, TurnExecutionMode.fromWire(null, hasPairedDaemons = true))
    }
}
