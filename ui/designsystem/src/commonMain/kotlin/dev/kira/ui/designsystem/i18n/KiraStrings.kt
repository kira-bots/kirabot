package dev.kira.ui.designsystem.i18n

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection

enum class KiraLanguage(val tag: String, val isRtl: Boolean) {
    EN("en", isRtl = false),
    AR("ar", isRtl = true),
}

/**
 * Complete bilingual English & Arabic UI string catalog (T-R1-UI-12, UI plan §8).
 * Every key is populated in both [English] and [Arabic]; [KiraStringsTest] enforces zero missing or blank keys.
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
    val searchPlaceholder: String,
    val noResults: String,
    val memoryTitle: String,
    val memoryPendingTitle: String,
    val confirm: String,
    val forget: String,
    val cancel: String,
    val forgetMemoryTitle: String,
    val forgetMemoryMessage: String,
    val removeMachine: String,
    val removeMachineTitle: String,
    val removeMachineMessage: String,
    val disconnectServer: String,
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
) {
    fun allValues(): Map<String, String> = mapOf(
        "appName" to appName, "tabChat" to tabChat, "tabSearch" to tabSearch, "tabMemory" to tabMemory,
        "tabMachines" to tabMachines, "tabVoice" to tabVoice, "tabInbox" to tabInbox, "tabSettings" to tabSettings,
        "newChat" to newChat, "composerPlaceholder" to composerPlaceholder, "send" to send, "stop" to stop,
        "retry" to retry, "attach" to attach, "searchPlaceholder" to searchPlaceholder, "noResults" to noResults,
        "memoryTitle" to memoryTitle, "memoryPendingTitle" to memoryPendingTitle, "confirm" to confirm,
        "forget" to forget, "machinesTitle" to machinesTitle, "addMachine" to addMachine, "whatChanged" to whatChanged,
        "cancel" to cancel, "forgetMemoryTitle" to forgetMemoryTitle, "forgetMemoryMessage" to forgetMemoryMessage,
        "removeMachine" to removeMachine, "removeMachineTitle" to removeMachineTitle, "removeMachineMessage" to removeMachineMessage,
        "disconnectServer" to disconnectServer, "disconnectServerTitle" to disconnectServerTitle, "disconnectServerMessage" to disconnectServerMessage,
        "voiceTitle" to voiceTitle, "startVoice" to startVoice, "endVoice" to endVoice, "captionsLabel" to captionsLabel,
        "mcpTitle" to mcpTitle, "addMcpServer" to addMcpServer, "inboxTitle" to inboxTitle, "todayTitle" to todayTitle,
        "addReminder" to addReminder, "settingsTitle" to settingsTitle, "privacyViewTitle" to privacyViewTitle,
        "diagnosticsTitle" to diagnosticsTitle, "backupTitle" to backupTitle, "onboardingWelcome" to onboardingWelcome,
        "onboardingSkip" to onboardingSkip, "onboardingContinue" to onboardingContinue, "lockedTitle" to lockedTitle,
        "unlock" to unlock, "galleryLabel" to galleryLabel,
    )

    companion object {
        val English = KiraStrings(
            appName = "Kira",
            tabChat = "Chats",
            tabSearch = "Search",
            tabMemory = "Memory",
            tabMachines = "Agents",
            tabVoice = "Voice",
            tabInbox = "Inbox",
            tabSettings = "Settings",
            newChat = "New chat",
            composerPlaceholder = "Message Kira",
            send = "Send",
            stop = "Stop",
            retry = "Retry",
            attach = "Attach",
            searchPlaceholder = "Search conversations...",
            noResults = "No matching conversations yet.",
            memoryTitle = "Memory",
            memoryPendingTitle = "Waiting for review",
            confirm = "Save",
            forget = "Forget",
            cancel = "Cancel",
            forgetMemoryTitle = "Forget this memory?",
            forgetMemoryMessage = "Kira will stop using this detail from memory.",
            removeMachine = "Remove",
            removeMachineTitle = "Remove this machine?",
            removeMachineMessage = "This machine and its threads will disappear from Kira's workspace list.",
            disconnectServer = "Disconnect",
            disconnectServerTitle = "Disconnect this server?",
            disconnectServerMessage = "Its tools will no longer be available in Kira.",
            machinesTitle = "Workspaces",
            addMachine = "Pair machine",
            whatChanged = "What changed",
            voiceTitle = "Voice",
            startVoice = "Start voice",
            endVoice = "End",
            captionsLabel = "Transcript",
            mcpTitle = "Tools",
            addMcpServer = "Connect tool",
            inboxTitle = "Inbox",
            todayTitle = "Today",
            addReminder = "New reminder",
            settingsTitle = "Settings",
            privacyViewTitle = "Network activity",
            diagnosticsTitle = "Diagnostics",
            backupTitle = "Encrypted backup",
            onboardingWelcome = "Your private personal AI assistant.",
            onboardingSkip = "Skip for now",
            onboardingContinue = "Continue",
            lockedTitle = "Kira is locked",
            unlock = "Unlock",
            galleryLabel = "Component gallery",
        )

        val Arabic = KiraStrings(
            appName = "كيرا",
            tabChat = "المحادثات",
            tabSearch = "البحث",
            tabMemory = "الذاكرة",
            tabMachines = "الوكلاء",
            tabVoice = "الصوت",
            tabInbox = "الوارد",
            tabSettings = "الإعدادات",
            newChat = "محادثة جديدة",
            composerPlaceholder = "راسل كيرا",
            send = "إرسال",
            stop = "إيقاف",
            retry = "إعادة المحاولة",
            attach = "إرفاق",
            searchPlaceholder = "ابحث في المحادثات...",
            noResults = "لا توجد نتائج مطابقة بعد.",
            memoryTitle = "الذاكرة",
            memoryPendingTitle = "بانتظار المراجعة",
            confirm = "حفظ",
            forget = "نسيان",
            cancel = "إلغاء",
            forgetMemoryTitle = "هل تريد حذف هذه الذكرى؟",
            forgetMemoryMessage = "سيتوقف كيرا عن استخدام هذه المعلومة المحفوظة في الذاكرة.",
            removeMachine = "إزالة",
            removeMachineTitle = "هل تريد إزالة هذا الجهاز؟",
            removeMachineMessage = "سيختفي هذا الجهاز ومحادثاته من قائمة مساحات العمل في كيرا.",
            disconnectServer = "قطع الاتصال",
            disconnectServerTitle = "هل تريد قطع الاتصال بهذا الخادم؟",
            disconnectServerMessage = "لن تتوفر أدوات هذا الخادم في كيرا بعد الآن.",
            machinesTitle = "مساحات العمل",
            addMachine = "ربط جهاز",
            whatChanged = "ما الذي تغيّر",
            voiceTitle = "الصوت",
            startVoice = "بدء الصوت",
            endVoice = "إنهاء",
            captionsLabel = "النص المباشر",
            mcpTitle = "الأدوات",
            addMcpServer = "ربط أداة",
            inboxTitle = "الوارد",
            todayTitle = "اليوم",
            addReminder = "تذكير جديد",
            settingsTitle = "الإعدادات",
            privacyViewTitle = "نشاط الشبكة",
            diagnosticsTitle = "التشخيص",
            backupTitle = "نسخ احتياطي مشفّر",
            onboardingWelcome = "مساعدك الشخصي الذكي بخصوصية كاملة.",
            onboardingSkip = "تخطي الآن",
            onboardingContinue = "متابعة",
            lockedTitle = "كيرا مقفل",
            unlock = "فتح القفل",
            galleryLabel = "معرض المكوّنات",
        )

        fun forLanguage(lang: KiraLanguage): KiraStrings = when (lang) {
            KiraLanguage.EN -> English
            KiraLanguage.AR -> Arabic
        }
    }
}

val LocalKiraStrings = staticCompositionLocalOf { KiraStrings.English }
val LocalKiraLanguage = staticCompositionLocalOf { KiraLanguage.EN }

@Composable
fun ProvideKiraLocale(language: KiraLanguage, content: @Composable () -> Unit) {
    val direction = if (language.isRtl) LayoutDirection.Rtl else LayoutDirection.Ltr
    CompositionLocalProvider(
        LocalKiraLanguage provides language,
        LocalKiraStrings provides KiraStrings.forLanguage(language),
        LocalLayoutDirection provides direction,
        content = content,
    )
}
