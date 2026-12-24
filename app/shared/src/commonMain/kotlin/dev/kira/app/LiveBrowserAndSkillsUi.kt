package dev.kira.app

import dev.kira.domain.orchestrator.BrowserAgentStatus
import dev.kira.domain.orchestrator.BrowserSessionState
import dev.kira.domain.orchestrator.BrowserTarget
import dev.kira.domain.orchestrator.KIND_BROWSER_COMMIT
import dev.kira.domain.orchestrator.KIND_BROWSER_OPEN
import dev.kira.domain.orchestrator.SpaceSkill
import dev.kira.ui.chat.ChatApprovalUi
import dev.kira.ui.chat.LiveBrowserBarUi
import dev.kira.ui.chat.LiveBrowserStatusUi
import dev.kira.ui.memory.SkillItemUi

internal fun BrowserSessionState.toLiveBrowserBarUi(
    pendingApprovals: List<ChatApprovalUi> = emptyList(),
    daemonLabel: String? = null,
    canSyncToWorkspace: Boolean = false,
    syncingToWorkspace: Boolean = false,
    syncStatusMessage: String? = null,
    takeoverConnecting: Boolean = false,
    takeoverUnavailable: Boolean = false,
): LiveBrowserBarUi {
    val waitingApproval = pendingApprovals.any { it.kind == KIND_BROWSER_OPEN || it.kind == KIND_BROWSER_COMMIT }
    val mappedStatus = when {
        userHasControl || status == BrowserAgentStatus.USER_CONTROL -> LiveBrowserStatusUi.USER_CONTROL
        waitingApproval || status == BrowserAgentStatus.WAITING_APPROVAL -> LiveBrowserStatusUi.WAITING_APPROVAL
        loading || status == BrowserAgentStatus.LOADING -> LiveBrowserStatusUi.LOADING
        status == BrowserAgentStatus.ERROR -> LiveBrowserStatusUi.ERROR
        else -> LiveBrowserStatusUi.BROWSING
    }
    return LiveBrowserBarUi(
        url = url,
        domain = domain,
        title = title,
        status = mappedStatus,
        userHasControl = userHasControl,
        sheetOpen = sheetOpen,
        incognito = incognito,
        isDaemonTarget = target == BrowserTarget.DAEMON,
        daemonLabel = daemonLabel?.takeIf { it.isNotBlank() },
        canSyncToWorkspace = canSyncToWorkspace && !incognito,
        syncingToWorkspace = syncingToWorkspace,
        syncStatusMessage = syncStatusMessage,
        takeoverConnecting = takeoverConnecting,
        takeoverUnavailable = takeoverUnavailable,
    )
}

internal fun SpaceSkill.toSkillItemUi(): SkillItemUi = SkillItemUi(
    id = id,
    slug = slug,
    name = name,
    description = description,
    activation = activation.wire,
    trust = trust.wire,
    sha256 = sha256,
    bodyMd = bodyMd,
    isGlobal = spaceId == null,
)
