package dev.kira.ui.designsystem.components

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runComposeUiTest
import dev.kira.ui.kit.theme.KiraTheme
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class RichChatUiTest {
    @Test fun approvalLocksUntilRollbackAndAllowsRetry() = runComposeUiTest {
        val error = mutableStateOf<String?>(null)
        val calls = mutableListOf<String>()
        setContent {
            KiraTheme(dark = true) {
                KiraApprovalCard(
                    "request", "Git", "git push", "{}", false, false,
                    onApprove = { calls.add("approve") }, onDeny = { calls.add("deny") },
                    onApproveSession = { calls.add("session") },
                    onEnableFullAutonomy = { calls.add("workspace") },
                    workspaceLabel = "Studio", errorMessage = error.value,
                )
            }
        }
        onNodeWithTag("approval.request.session").performClick()
        onNodeWithTag("approval.request.progress").assertExists()
        onNodeWithTag("approval.request.approve").assertIsNotEnabled()
        onNodeWithTag("approval.request.deny").assertIsNotEnabled()
        runOnIdle { error.value = "Try again" }
        onNodeWithTag("approval.request.progress").assertDoesNotExist()
        onNodeWithText("Try again", useUnmergedTree = true).assertExists()
        onNodeWithTag("approval.request.autonomy").performClick()
        assertEquals(listOf("session", "workspace"), calls)
    }

    @Test fun diagnosticsRequireDebugAndOnlyExportOnTap() = runComposeUiTest {
        val debug = mutableStateOf(false)
        var exported: String? = null
        setContent {
            KiraTheme(dark = true) {
                KiraMessageBubble(
                    "Kira",
                    """[[kira-bug-report]]{"rootCause":"Timeout","severity":"high","logSlice":"line 3"}[[/kira-bug-report]]""",
                    false,
                    debugReportsEnabled = debug.value,
                    onExportBugReportSlice = { exported = it },
                )
            }
        }
        onNodeWithText("Timeout").assertDoesNotExist()
        runOnIdle { debug.value = true }
        onNodeWithText("Timeout").assertExists()
        onNodeWithText("line 3").assertDoesNotExist()
        assertEquals(null, exported)
        onNodeWithTag("rich.report.export").performClick()
        assertEquals("line 3", exported)
    }

    @Test fun promptRequiresAnExplicitTap() = runComposeUiTest {
        val events = mutableListOf<List<String>>()
        setContent {
            KiraTheme(dark = false) {
                KiraMessageBubble(
                    "Kira",
                    """[[kira-ui]]{"type":"actions","items":[{"actionType":"prompt","payload":"more","label":"Continue"}]}[[/kira-ui]]""",
                    false,
                    onRichUiAction = { type, payload, label -> events.add(listOf(type, payload, label)) },
                )
            }
        }
        assertEquals(0, events.size)
        onNodeWithTag("rich.action.prompt").performClick()
        assertEquals(listOf(listOf("prompt", "more", "Continue")), events)
    }
}
