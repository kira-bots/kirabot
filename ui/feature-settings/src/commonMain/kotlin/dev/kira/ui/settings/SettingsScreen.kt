package dev.kira.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.kira.ui.designsystem.components.KiraCard
import dev.kira.ui.designsystem.components.KiraDivider
import dev.kira.ui.designsystem.components.KiraIconKind
import dev.kira.ui.designsystem.components.KiraListRow
import dev.kira.ui.designsystem.components.KiraPillTone
import dev.kira.ui.designsystem.components.KiraSectionHeader
import dev.kira.ui.designsystem.components.KiraSegmentedControl
import dev.kira.ui.designsystem.components.KiraStatusPill
import dev.kira.ui.designsystem.components.KiraSwitch
import dev.kira.ui.designsystem.i18n.KiraLanguage
import dev.kira.ui.designsystem.i18n.LocalKiraLanguage
import dev.kira.ui.designsystem.i18n.LocalKiraStrings
import dev.kira.ui.designsystem.theme.Kira
import dev.kira.ui.designsystem.theme.KiraSpacing

@Immutable
data class EgressRowUi(
    val origin: String,
    val purpose: String,
    val result: String,
    val status: Int?,
)

@Immutable
data class SettingsScreenState(
    val appVersion: String = "1.0.0-rc.2",
    val darkTheme: Boolean = true,
    val appLockEnabled: Boolean = false,
    val quietHoursEnabled: Boolean = false,
    val egressLog: List<EgressRowUi> = emptyList(),
    val statusMessage: String? = null,
    val activeModel: String? = null,
)

/**
 * Clean, calm Settings & Privacy Audit view (T-R1-CORE-06) with full English and Arabic localization.
 */
@Composable
fun SettingsScreen(
    state: SettingsScreenState,
    onSelectLanguage: (KiraLanguage) -> Unit,
    onToggleDarkTheme: (Boolean) -> Unit,
    onToggleAppLock: (Boolean) -> Unit,
    onToggleQuietHours: (Boolean) -> Unit,
    onExportBackup: () -> Unit,
    onExportDiagnostics: () -> Unit,
    onOpenMcp: () -> Unit,
    onOpenGallery: () -> Unit,
    onSaveModel: suspend (ModelSetupInput) -> Boolean,
    showGallery: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val strings = LocalKiraStrings.current
    val lang = LocalKiraLanguage.current
    val isAr = lang == KiraLanguage.AR
    val colors = Kira.colors
    var showModelSetup by remember { mutableStateOf(false) }

    Box(
        modifier = modifier.fillMaxSize().testTag("settings.root"),
        contentAlignment = Alignment.TopCenter,
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 760.dp)
                .padding(horizontal = KiraSpacing.l, vertical = KiraSpacing.m),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            item {
                KiraSectionHeader(
                    title = strings.settingsTitle,
                    subtitle = if (isAr) "كيرا v${state.appVersion} · تخزين محلي مشفّر" else "Kira v${state.appVersion} · Private on-device storage",
                )
            }

            state.statusMessage?.let { msg ->
                item {
                    KiraStatusPill(msg, tone = KiraPillTone.SUCCESS, showDot = true)
                }
            }

            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    KiraListRow(
                        title = if (isAr) "إعداد النماذج" else "Model setup",
                        subtitle = state.activeModel ?: if (isAr) "اربط مزوّد نموذج" else "Connect a model provider",
                        leadingIcon = KiraIconKind.SPARKLES,
                        showChevron = true,
                        onClick = { showModelSetup = true },
                        modifier = Modifier.testTag("settings.models"),
                    )
                    Text(
                        text = if (isAr) "التفضيلات" else "Preferences",
                        style = Kira.typography.caption.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                    KiraCard(containerColor = colors.surfaceVariant) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                text = if (isAr) "اللغة" else "Language",
                                style = Kira.typography.label.copy(fontWeight = FontWeight.Medium),
                                color = colors.onSurface,
                            )
                            KiraSegmentedControl(
                                options = listOf("English", "العربية"),
                                selectedIndex = if (lang == KiraLanguage.EN) 0 else 1,
                                onSelect = { idx -> onSelectLanguage(if (idx == 0) KiraLanguage.EN else KiraLanguage.AR) },
                                modifier = Modifier.fillMaxWidth(),
                                optionTagPrefix = "settings.lang",
                            )
                        }
                        KiraDivider()
                        SettingsToggleRow(
                            title = if (isAr) "المظهر الداكن" else "Dark appearance",
                            subtitle = if (isAr) "ألوان داكنة مريحة للعين أثناء القراءة" else "Low-glare charcoal theme for comfortable reading",
                            checked = state.darkTheme,
                            onCheckedChange = onToggleDarkTheme,
                            testTag = "settings.dark",
                        )
                        KiraDivider()
                        SettingsToggleRow(
                            title = if (isAr) "قفل التطبيق" else "App lock",
                            subtitle = if (isAr) "طلب البصمة أو رمز الجهاز عند العودة لكيرا" else "Require biometric or device unlock when returning to Kira",
                            checked = state.appLockEnabled,
                            onCheckedChange = onToggleAppLock,
                            testTag = "settings.applock",
                        )
                        KiraDivider()
                        SettingsToggleRow(
                            title = if (isAr) "ساعات الهدوء" else "Quiet hours",
                            subtitle = if (isAr) "تأجيل التنبيهات غير العاجلة ليلاً" else "Hold non-urgent reminder notifications overnight",
                            checked = state.quietHoursEnabled,
                            onCheckedChange = onToggleQuietHours,
                            testTag = "settings.quiet",
                        )
                    }
                }
            }

            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = if (isAr) "الأدوات والبيانات" else "Tools & Data",
                        style = Kira.typography.caption.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                    KiraCard(containerColor = colors.surfaceVariant) {
                        KiraListRow(
                            title = strings.mcpTitle,
                            subtitle = if (isAr) "إدارة خوادم الأدوات وقواعد الموافقة" else "Manage connected tool servers and approval rules",
                            leadingIcon = KiraIconKind.MCP,
                            showChevron = true,
                            onClick = onOpenMcp,
                            modifier = Modifier.testTag("settings.mcp"),
                        )
                        KiraDivider()
                        KiraListRow(
                            title = strings.backupTitle,
                            subtitle = if (isAr) "تصدير نسخة مشفّرة من المحادثات والذاكرة" else "Export an encrypted snapshot of your local history and memory",
                            leadingIcon = KiraIconKind.LOCK,
                            showChevron = true,
                            onClick = onExportBackup,
                            modifier = Modifier.testTag("settings.backup"),
                        )
                        KiraDivider()
                        KiraListRow(
                            title = strings.diagnosticsTitle,
                            subtitle = if (isAr) "إنشاء تقرير تشخيصي خالٍ من البيانات الشخصية" else "Create a redacted troubleshooting report with no personal data",
                            leadingIcon = KiraIconKind.SHIELD,
                            showChevron = true,
                            onClick = onExportDiagnostics,
                            modifier = Modifier.testTag("settings.diagnostics"),
                        )
                        if (showGallery) {
                            KiraDivider()
                            KiraListRow(
                                title = strings.galleryLabel,
                                subtitle = if (isAr) "معاينة مكوّنات التصميم والمظهر الداكن واتجاه RTL" else "Inspect design primitives, dark mode, and RTL layout",
                                leadingIcon = KiraIconKind.LAYERS,
                                showChevron = true,
                                onClick = onOpenGallery,
                                modifier = Modifier.testTag("settings.gallery"),
                            )
                        }
                    }
                }
            }

            item {
                KiraSectionHeader(
                    title = strings.privacyViewTitle,
                    subtitle = if (isAr) {
                        "الاتصالات الصادرة من كيرا — العناوين والحالة فقط دون محتوى الرسائل"
                    } else {
                        "Outbound connections made by Kira — hosts and status only, never message bodies"
                    },
                )
            }

            if (state.egressLog.isEmpty()) {
                item {
                    KiraCard(containerColor = colors.surfaceVariant) {
                        Text(
                            text = if (isAr) "لم يتم تسجيل أي طلبات شبكة صادرة بعد." else "No outbound network requests recorded yet.",
                            style = Kira.typography.body,
                            color = colors.onSurfaceVariant,
                        )
                    }
                }
            } else {
                val recent = state.egressLog.take(25)
                itemsIndexed(recent) { idx, row ->
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            KiraStatusPill(row.purpose, tone = KiraPillTone.ACCENT)
                            KiraStatusPill(
                                text = row.result,
                                tone = if (row.result == "BLOCKED") KiraPillTone.DANGER else KiraPillTone.SUCCESS,
                                showDot = true,
                            )
                            row.status?.let { KiraStatusPill("HTTP $it") }
                        }
                        Text(
                            text = row.origin,
                            style = Kira.typography.caption.copy(fontFamily = FontFamily.Monospace),
                            color = colors.onSurfaceVariant,
                        )
                        if (idx < recent.lastIndex) {
                            Spacer(Modifier.height(4.dp))
                            KiraDivider()
                        }
                    }
                }
            }

            item { Spacer(Modifier.height(8.dp)) }
        }
    }
    if (showModelSetup) {
        ModelSetupSheet(onSave = onSaveModel, onDismiss = { showModelSetup = false })
    }
}

@Composable
private fun SettingsToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    testTag: String,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier.weight(1f).padding(end = 12.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = title,
                style = Kira.typography.body.copy(fontWeight = FontWeight.Medium),
                color = Kira.colors.onSurface,
            )
            Text(
                text = subtitle,
                style = Kira.typography.caption,
                color = Kira.colors.onSurfaceVariant,
            )
        }
        KiraSwitch(checked, onCheckedChange, modifier = Modifier.testTag(testTag), label = title)
    }
}
