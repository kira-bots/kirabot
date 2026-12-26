package dev.kira.ui.designsystem.i18n

import dev.kira.ui.kit.i18n.LocalAppLocale

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.key
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import dev.kira.ui.designsystem.resources.Res
import dev.kira.ui.designsystem.resources.add_machine
import dev.kira.ui.designsystem.resources.add_mcp_server
import dev.kira.ui.designsystem.resources.add_reminder
import dev.kira.ui.designsystem.resources.app_name
import dev.kira.ui.designsystem.resources.attach
import dev.kira.ui.designsystem.resources.attach_camera
import dev.kira.ui.designsystem.resources.attach_files
import dev.kira.ui.designsystem.resources.attach_photos
import dev.kira.ui.designsystem.resources.backup_title
import dev.kira.ui.designsystem.resources.browser_return_to_kira
import dev.kira.ui.designsystem.resources.browser_take_control
import dev.kira.ui.designsystem.resources.captions_label
import dev.kira.ui.designsystem.resources.composer_placeholder
import dev.kira.ui.designsystem.resources.confirm
import dev.kira.ui.designsystem.resources.diagnostics_title
import dev.kira.ui.designsystem.resources.end_voice
import dev.kira.ui.designsystem.resources.forget
import dev.kira.ui.designsystem.resources.gallery_label
import dev.kira.ui.designsystem.resources.inbox_title
import dev.kira.ui.designsystem.resources.live_browser_title
import dev.kira.ui.designsystem.resources.locked_title
import dev.kira.ui.designsystem.resources.machines_title
import dev.kira.ui.designsystem.resources.mcp_title
import dev.kira.ui.designsystem.resources.memory_pending_title
import dev.kira.ui.designsystem.resources.memory_title
import dev.kira.ui.designsystem.resources.new_chat
import dev.kira.ui.designsystem.resources.no_results
import dev.kira.ui.designsystem.resources.onboarding_continue
import dev.kira.ui.designsystem.resources.onboarding_skip
import dev.kira.ui.designsystem.resources.onboarding_welcome
import dev.kira.ui.designsystem.resources.privacy_view_title
import dev.kira.ui.designsystem.resources.retry
import dev.kira.ui.designsystem.resources.search_placeholder
import dev.kira.ui.designsystem.resources.send
import dev.kira.ui.designsystem.resources.settings_title
import dev.kira.ui.designsystem.resources.skills_title
import dev.kira.ui.designsystem.resources.start_voice
import dev.kira.ui.designsystem.resources.stop
import dev.kira.ui.designsystem.resources.tab_chat
import dev.kira.ui.designsystem.resources.tab_inbox
import dev.kira.ui.designsystem.resources.tab_machines
import dev.kira.ui.designsystem.resources.tab_memory
import dev.kira.ui.designsystem.resources.tab_search
import dev.kira.ui.designsystem.resources.tab_settings
import dev.kira.ui.designsystem.resources.tab_voice
import dev.kira.ui.designsystem.resources.threads_title
import dev.kira.ui.designsystem.resources.today_title
import dev.kira.ui.designsystem.resources.unlock
import dev.kira.ui.designsystem.resources.voice_title
import dev.kira.ui.designsystem.resources.what_changed
import dev.kira.ui.designsystem.resources.cancel
import dev.kira.ui.designsystem.resources.forget_memory_title
import dev.kira.ui.designsystem.resources.forget_memory_message
import dev.kira.ui.designsystem.resources.remove
import dev.kira.ui.designsystem.resources.remove_machine_title
import dev.kira.ui.designsystem.resources.remove_machine_message
import dev.kira.ui.designsystem.resources.disconnect
import dev.kira.ui.designsystem.resources.disconnect_server_title
import dev.kira.ui.designsystem.resources.disconnect_server_message
import org.jetbrains.compose.resources.stringResource

enum class KiraLanguage(val tag: String, val isRtl: Boolean) {
    EN("en", isRtl = false),
    AR("ar", isRtl = true),
}

/**
 * Complete bilingual English & Arabic UI string catalog (T-R1-UI-12, UI plan §8). The text lives in the compose
 * string resources (`composeResources/values` and `values-ar`); `KiraStringResourcesTest` checks that both files
 * have the same keys, no blank values and matching placeholders.
 */
@Immutable
data class KiraStrings(
    val appName: String,
    val tabChat: String,
    val tabSearch: String,
    val tabMemory: String,
    val tabMachines: String,
    val tabVoice: String,
    val tabInbox: String,
    val tabSettings: String,
    val newChat: String,
    val composerPlaceholder: String,
    val send: String,
    val stop: String,
    val retry: String,
    val attach: String,
    val attachCamera: String,
    val attachPhotos: String,
    val attachFiles: String,
    val threadsTitle: String,
    val searchPlaceholder: String,
    val noResults: String,
    val memoryTitle: String,
    val memoryPendingTitle: String,
    val confirm: String,
    val forget: String,
    val cancel: String,
    val forgetMemoryTitle: String,
    val forgetMemoryMessage: String,
    val remove: String,
    val removeMachineTitle: String,
    val removeMachineMessage: String,
    val disconnect: String,
    val disconnectServerTitle: String,
    val disconnectServerMessage: String,
    val machinesTitle: String,
    val addMachine: String,
    val whatChanged: String,
    val voiceTitle: String,
    val startVoice: String,
    val endVoice: String,
    val captionsLabel: String,
    val mcpTitle: String,
    val addMcpServer: String,
    val inboxTitle: String,
    val todayTitle: String,
    val addReminder: String,
    val settingsTitle: String,
    val privacyViewTitle: String,
    val diagnosticsTitle: String,
    val backupTitle: String,
    val onboardingWelcome: String,
    val onboardingSkip: String,
    val onboardingContinue: String,
    val lockedTitle: String,
    val unlock: String,
    val galleryLabel: String,
    val liveBrowserTitle: String,
    val browserTakeControl: String,
    val browserReturnToKira: String,
    val skillsTitle: String,
) {
    fun allValues(): Map<String, String> = mapOf(
        "appName" to appName,
        "tabChat" to tabChat,
        "tabSearch" to tabSearch,
        "tabMemory" to tabMemory,
        "tabMachines" to tabMachines,
        "tabVoice" to tabVoice,
        "tabInbox" to tabInbox,
        "tabSettings" to tabSettings,
        "newChat" to newChat,
        "composerPlaceholder" to composerPlaceholder,
        "send" to send,
        "stop" to stop,
        "retry" to retry,
        "attach" to attach,
        "attachCamera" to attachCamera,
        "attachPhotos" to attachPhotos,
        "attachFiles" to attachFiles,
        "threadsTitle" to threadsTitle,
        "searchPlaceholder" to searchPlaceholder,
        "noResults" to noResults,
        "memoryTitle" to memoryTitle,
        "memoryPendingTitle" to memoryPendingTitle,
        "confirm" to confirm,
        "forget" to forget,
        "cancel" to cancel,
        "forgetMemoryTitle" to forgetMemoryTitle,
        "forgetMemoryMessage" to forgetMemoryMessage,
        "remove" to remove,
        "removeMachineTitle" to removeMachineTitle,
        "removeMachineMessage" to removeMachineMessage,
        "disconnect" to disconnect,
        "disconnectServerTitle" to disconnectServerTitle,
        "disconnectServerMessage" to disconnectServerMessage,
        "machinesTitle" to machinesTitle,
        "addMachine" to addMachine,
        "whatChanged" to whatChanged,
        "voiceTitle" to voiceTitle,
        "startVoice" to startVoice,
        "endVoice" to endVoice,
        "captionsLabel" to captionsLabel,
        "mcpTitle" to mcpTitle,
        "addMcpServer" to addMcpServer,
        "inboxTitle" to inboxTitle,
        "todayTitle" to todayTitle,
        "addReminder" to addReminder,
        "settingsTitle" to settingsTitle,
        "privacyViewTitle" to privacyViewTitle,
        "diagnosticsTitle" to diagnosticsTitle,
        "backupTitle" to backupTitle,
        "onboardingWelcome" to onboardingWelcome,
        "onboardingSkip" to onboardingSkip,
        "onboardingContinue" to onboardingContinue,
        "lockedTitle" to lockedTitle,
        "unlock" to unlock,
        "galleryLabel" to galleryLabel,
        "liveBrowserTitle" to liveBrowserTitle,
        "browserTakeControl" to browserTakeControl,
        "browserReturnToKira" to browserReturnToKira,
        "skillsTitle" to skillsTitle,
    )

    companion object {
        /** Placeholder shown only when a composable renders outside [ProvideKiraLocale]: each value is its key. */
        val KeysOnly: KiraStrings = KiraStrings(
            appName = "appName",
            tabChat = "tabChat",
            tabSearch = "tabSearch",
            tabMemory = "tabMemory",
            tabMachines = "tabMachines",
            tabVoice = "tabVoice",
            tabInbox = "tabInbox",
            tabSettings = "tabSettings",
            newChat = "newChat",
            composerPlaceholder = "composerPlaceholder",
            send = "send",
            stop = "stop",
            retry = "retry",
            attach = "attach",
            attachCamera = "attachCamera",
            attachPhotos = "attachPhotos",
            attachFiles = "attachFiles",
            threadsTitle = "threadsTitle",
            searchPlaceholder = "searchPlaceholder",
            noResults = "noResults",
            memoryTitle = "memoryTitle",
            memoryPendingTitle = "memoryPendingTitle",
            confirm = "confirm",
            forget = "forget",
            cancel = "cancel",
            forgetMemoryTitle = "forgetMemoryTitle",
            forgetMemoryMessage = "forgetMemoryMessage",
            remove = "remove",
            removeMachineTitle = "removeMachineTitle",
            removeMachineMessage = "removeMachineMessage",
            disconnect = "disconnect",
            disconnectServerTitle = "disconnectServerTitle",
            disconnectServerMessage = "disconnectServerMessage",
            machinesTitle = "machinesTitle",
            addMachine = "addMachine",
            whatChanged = "whatChanged",
            voiceTitle = "voiceTitle",
            startVoice = "startVoice",
            endVoice = "endVoice",
            captionsLabel = "captionsLabel",
            mcpTitle = "mcpTitle",
            addMcpServer = "addMcpServer",
            inboxTitle = "inboxTitle",
            todayTitle = "todayTitle",
            addReminder = "addReminder",
            settingsTitle = "settingsTitle",
            privacyViewTitle = "privacyViewTitle",
            diagnosticsTitle = "diagnosticsTitle",
            backupTitle = "backupTitle",
            onboardingWelcome = "onboardingWelcome",
            onboardingSkip = "onboardingSkip",
            onboardingContinue = "onboardingContinue",
            lockedTitle = "lockedTitle",
            unlock = "unlock",
            galleryLabel = "galleryLabel",
            liveBrowserTitle = "liveBrowserTitle",
            browserTakeControl = "browserTakeControl",
            browserReturnToKira = "browserReturnToKira",
            skillsTitle = "skillsTitle",
        )
    }
}

/** Builds the catalog for the current app locale from the compose string resources (values, values-ar). */
@Composable
fun rememberKiraStrings(): KiraStrings = KiraStrings(
    appName = stringResource(Res.string.app_name),
    tabChat = stringResource(Res.string.tab_chat),
    tabSearch = stringResource(Res.string.tab_search),
    tabMemory = stringResource(Res.string.tab_memory),
    tabMachines = stringResource(Res.string.tab_machines),
    tabVoice = stringResource(Res.string.tab_voice),
    tabInbox = stringResource(Res.string.tab_inbox),
    tabSettings = stringResource(Res.string.tab_settings),
    newChat = stringResource(Res.string.new_chat),
    composerPlaceholder = stringResource(Res.string.composer_placeholder),
    send = stringResource(Res.string.send),
    stop = stringResource(Res.string.stop),
    retry = stringResource(Res.string.retry),
    attach = stringResource(Res.string.attach),
    attachCamera = stringResource(Res.string.attach_camera),
    attachPhotos = stringResource(Res.string.attach_photos),
    attachFiles = stringResource(Res.string.attach_files),
    threadsTitle = stringResource(Res.string.threads_title),
    searchPlaceholder = stringResource(Res.string.search_placeholder),
    noResults = stringResource(Res.string.no_results),
    memoryTitle = stringResource(Res.string.memory_title),
    memoryPendingTitle = stringResource(Res.string.memory_pending_title),
    confirm = stringResource(Res.string.confirm),
    forget = stringResource(Res.string.forget),
    cancel = stringResource(Res.string.cancel),
    forgetMemoryTitle = stringResource(Res.string.forget_memory_title),
    forgetMemoryMessage = stringResource(Res.string.forget_memory_message),
    remove = stringResource(Res.string.remove),
    removeMachineTitle = stringResource(Res.string.remove_machine_title),
    removeMachineMessage = stringResource(Res.string.remove_machine_message),
    disconnect = stringResource(Res.string.disconnect),
    disconnectServerTitle = stringResource(Res.string.disconnect_server_title),
    disconnectServerMessage = stringResource(Res.string.disconnect_server_message),
    machinesTitle = stringResource(Res.string.machines_title),
    addMachine = stringResource(Res.string.add_machine),
    whatChanged = stringResource(Res.string.what_changed),
    voiceTitle = stringResource(Res.string.voice_title),
    startVoice = stringResource(Res.string.start_voice),
    endVoice = stringResource(Res.string.end_voice),
    captionsLabel = stringResource(Res.string.captions_label),
    mcpTitle = stringResource(Res.string.mcp_title),
    addMcpServer = stringResource(Res.string.add_mcp_server),
    inboxTitle = stringResource(Res.string.inbox_title),
    todayTitle = stringResource(Res.string.today_title),
    addReminder = stringResource(Res.string.add_reminder),
    settingsTitle = stringResource(Res.string.settings_title),
    privacyViewTitle = stringResource(Res.string.privacy_view_title),
    diagnosticsTitle = stringResource(Res.string.diagnostics_title),
    backupTitle = stringResource(Res.string.backup_title),
    onboardingWelcome = stringResource(Res.string.onboarding_welcome),
    onboardingSkip = stringResource(Res.string.onboarding_skip),
    onboardingContinue = stringResource(Res.string.onboarding_continue),
    lockedTitle = stringResource(Res.string.locked_title),
    unlock = stringResource(Res.string.unlock),
    galleryLabel = stringResource(Res.string.gallery_label),
    liveBrowserTitle = stringResource(Res.string.live_browser_title),
    browserTakeControl = stringResource(Res.string.browser_take_control),
    browserReturnToKira = stringResource(Res.string.browser_return_to_kira),
    skillsTitle = stringResource(Res.string.skills_title),
)

val LocalKiraStrings = staticCompositionLocalOf { KiraStrings.KeysOnly }
val LocalKiraLanguage = staticCompositionLocalOf { KiraLanguage.EN }

/**
 * Applies the in-app language: sets the locale the string resources resolve against, remounts the content when
 * the language changes so every `stringResource` reloads, and provides the RTL layout direction for Arabic.
 */
@Composable
fun ProvideKiraLocale(language: KiraLanguage, content: @Composable () -> Unit) {
    val direction = if (language.isRtl) LayoutDirection.Rtl else LayoutDirection.Ltr
    CompositionLocalProvider(LocalAppLocale provides language.tag) {
        key(language) {
            CompositionLocalProvider(
                LocalKiraLanguage provides language,
                LocalKiraStrings provides rememberKiraStrings(),
                LocalLayoutDirection provides direction,
                content = content,
            )
        }
    }
}
