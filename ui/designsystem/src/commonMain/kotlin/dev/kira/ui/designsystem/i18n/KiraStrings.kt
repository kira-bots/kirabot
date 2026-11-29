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
    val storeUnavailable: String,
    val storeKeyLost: String,
    val storeNewerVersion: String,
    val storeUpgradeFailed: String,
    val storeKeyUnreadable: String,
    val storeFailed: String,
    val storeNotOpenStatus: String,
) {
    fun allValues(): Map<String, String> = mapOf(
        "appName" to appName, "tabChat" to tabChat, "tabSearch" to tabSearch, "tabMemory" to tabMemory,
        "tabMachines" to tabMachines, "tabVoice" to tabVoice, "tabInbox" to tabInbox, "tabSettings" to tabSettings,
        "newChat" to newChat, "composerPlaceholder" to composerPlaceholder, "send" to send, "stop" to stop,
        "retry" to retry, "attach" to attach, "searchPlaceholder" to searchPlaceholder, "noResults" to noResults,
        "memoryTitle" to memoryTitle, "memoryPendingTitle" to memoryPendingTitle, "confirm" to confirm,
        "forget" to forget, "machinesTitle" to machinesTitle, "addMachine" to addMachine, "whatChanged" to whatChanged,
        "voiceTitle" to voiceTitle, "startVoice" to startVoice, "endVoice" to endVoice, "captionsLabel" to captionsLabel,
        "mcpTitle" to mcpTitle, "addMcpServer" to addMcpServer, "inboxTitle" to inboxTitle, "todayTitle" to todayTitle,
        "addReminder" to addReminder, "settingsTitle" to settingsTitle, "privacyViewTitle" to privacyViewTitle,
        "diagnosticsTitle" to diagnosticsTitle, "backupTitle" to backupTitle, "onboardingWelcome" to onboardingWelcome,
        "onboardingSkip" to onboardingSkip, "onboardingContinue" to onboardingContinue, "lockedTitle" to lockedTitle,
        "unlock" to unlock, "galleryLabel" to galleryLabel, "storeUnavailable" to storeUnavailable,
        "storeKeyLost" to storeKeyLost, "storeNewerVersion" to storeNewerVersion,
        "storeUpgradeFailed" to storeUpgradeFailed, "storeKeyUnreadable" to storeKeyUnreadable,
        "storeFailed" to storeFailed, "storeNotOpenStatus" to storeNotOpenStatus,
    )

    companion object {
        val English = KiraStrings(
            appName = "Kira",
            tabChat = "Chats",
            tabSearch = "Search",
            tabMemory = "Memory",
            tabMachines = "Machines",
            tabVoice = "Voice",
            tabInbox = "Inbox",
            tabSettings = "Settings",
            newChat = "New chat",
            composerPlaceholder = "Message Kira...",
            send = "Send",
            stop = "Stop",
            retry = "Retry",
            attach = "Attach",
            searchPlaceholder = "Search conversations (English or Arabic)...",
            noResults = "No matching conversations yet.",
            memoryTitle = "Memory",
            memoryPendingTitle = "Pending confirmation",
            confirm = "Confirm",
            forget = "Forget",
            machinesTitle = "T3 Machines",
            addMachine = "Add machine",
            whatChanged = "What changed",
            voiceTitle = "Live Voice",
            startVoice = "Start live voice",
            endVoice = "End session",
            captionsLabel = "Live captions",
            mcpTitle = "MCP Servers",
            addMcpServer = "Add MCP server",
            inboxTitle = "Inbox & Reminders",
            todayTitle = "Today",
            addReminder = "New reminder",
            settingsTitle = "Settings",
            privacyViewTitle = "Where did my data go?",
            diagnosticsTitle = "Diagnostics",
            backupTitle = "Encrypted Backup",
            onboardingWelcome = "Welcome to Kira — your private personal assistant.",
            onboardingSkip = "Skip for now",
            onboardingContinue = "Continue",
            lockedTitle = "Kira is locked",
            unlock = "Unlock",
            galleryLabel = "Component gallery",
            storeUnavailable = "Kira can't open your encrypted data yet because this device's secure key storage is " +
                "locked or unavailable. Unlock your device, then tap Retry. Your data hasn't been changed.",
            storeKeyLost = "Kira can't find the key for your encrypted data on this device, so the data can't be opened. " +
                "Kira hasn't deleted anything. If you have an encrypted backup, you can restore it.",
            storeNewerVersion = "Your data was saved by a newer version of Kira. Update the app to open it. " +
                "Your data hasn't been changed.",
            storeUpgradeFailed = "Kira couldn't finish updating your data for this version. Tap Retry. " +
                "Kira hasn't deleted anything.",
            storeKeyUnreadable = "The key for your encrypted data couldn't be read. Tap Retry. " +
                "Kira hasn't changed or deleted your data.",
            storeFailed = "Kira couldn't open your encrypted data. Tap Retry. Your data hasn't been changed.",
            storeNotOpenStatus = "Encrypted data not open",
        )

        val Arabic = KiraStrings(
            appName = "كيرا",
            tabChat = "المحادثات",
            tabSearch = "البحث",
            tabMemory = "الذاكرة",
            tabMachines = "الأجهزة",
            tabVoice = "الصوت",
            tabInbox = "الوارد",
            tabSettings = "الإعدادات",
            newChat = "محادثة جديدة",
            composerPlaceholder = "اكتب رسالة لكيرا...",
            send = "إرسال",
            stop = "إيقاف",
            retry = "إعادة المحاولة",
            attach = "إرفاق",
            searchPlaceholder = "ابحث في المحادثات (بالعربية أو الإنجليزية)...",
            noResults = "لا توجد نتائج مطابقة بعد.",
            memoryTitle = "الذاكرة",
            memoryPendingTitle = "بانتظار التأكيد",
            confirm = "تأكيد",
            forget = "نسيان",
            machinesTitle = "أجهزة T3",
            addMachine = "إضافة جهاز",
            whatChanged = "ما الذي تغيّر",
            voiceTitle = "المحادثة الصوتية المباشرة",
            startVoice = "بدء الصوت المباشر",
            endVoice = "إنهاء الجلسة",
            captionsLabel = "الترجمة المباشرة",
            mcpTitle = "خوادم MCP",
            addMcpServer = "إضافة خادم MCP",
            inboxTitle = "الوارد والتذكيرات",
            todayTitle = "اليوم",
            addReminder = "تذكير جديد",
            settingsTitle = "الإعدادات",
            privacyViewTitle = "أين ذهبت بياناتي؟",
            diagnosticsTitle = "التشخيص",
            backupTitle = "نسخ احتياطي مشفّر",
            onboardingWelcome = "أهلاً بك في كيرا — مساعدك الشخصي الخاص.",
            onboardingSkip = "تخطي الآن",
            onboardingContinue = "متابعة",
            lockedTitle = "كيرا مقفل",
            unlock = "فتح القفل",
            galleryLabel = "معرض المكوّنات",
            storeUnavailable = "لا يستطيع كيرا فتح بياناتك المشفّرة الآن لأن مخزن المفاتيح الآمن في هذا الجهاز مقفل أو " +
                "غير متاح. افتح قفل جهازك ثم اضغط إعادة المحاولة. لم تتغيّر بياناتك.",
            storeKeyLost = "لا يجد كيرا مفتاح بياناتك المشفّرة على هذا الجهاز، لذلك لا يمكن فتحها. لم يحذف كيرا أي شيء. " +
                "إن كانت لديك نسخة احتياطية مشفّرة، يمكنك استعادتها.",
            storeNewerVersion = "حُفظت بياناتك بإصدار أحدث من كيرا. حدّث التطبيق لفتحها. لم تتغيّر بياناتك.",
            storeUpgradeFailed = "لم يتمكّن كيرا من إكمال تحديث بياناتك لهذا الإصدار. اضغط إعادة المحاولة. لم يحذف كيرا أي شيء.",
            storeKeyUnreadable = "تعذّرت قراءة مفتاح بياناتك المشفّرة. اضغط إعادة المحاولة. لم يغيّر كيرا بياناتك ولم يحذفها.",
            storeFailed = "تعذّر على كيرا فتح بياناتك المشفّرة. اضغط إعادة المحاولة. لم تتغيّر بياناتك.",
            storeNotOpenStatus = "البيانات المشفّرة غير مفتوحة",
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
