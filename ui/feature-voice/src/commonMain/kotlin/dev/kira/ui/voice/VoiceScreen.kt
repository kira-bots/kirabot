package dev.kira.ui.voice

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.kira.ui.designsystem.components.KiraCard
import dev.kira.ui.designsystem.components.KiraCircleIconButton
import dev.kira.ui.designsystem.components.KiraDivider
import dev.kira.ui.designsystem.components.KiraIconKind
import dev.kira.ui.designsystem.components.KiraPillTone
import dev.kira.ui.designsystem.components.KiraPrimaryPillButton
import dev.kira.ui.designsystem.components.KiraStatusPill
import dev.kira.ui.designsystem.components.KiraVectorIcon
import dev.kira.ui.designsystem.components.KiraVoiceVisualizer
import dev.kira.ui.designsystem.components.kiraClickable
import dev.kira.ui.designsystem.i18n.KiraLanguage
import dev.kira.ui.designsystem.i18n.LocalKiraLanguage
import dev.kira.ui.designsystem.i18n.LocalKiraStrings
import dev.kira.ui.designsystem.theme.Kira
import dev.kira.ui.designsystem.theme.KiraSpacing

@Immutable
data class VoiceScreenState(
    val sessionState: String = "Idle",
    val active: Boolean = false,
    val micActive: Boolean = false,
    val routeLabel: String = "OpenAI Realtime · Gemini Live",
    val captionsText: String = "",
    val costFormatted: String = "$0.00",
    val softCapWarned: Boolean = false,
    val micMuted: Boolean = false,
    val issue: VoiceIssue? = null,
)

enum class VoiceIssue(val english: String, val arabic: String) {
    NEEDS_SETUP(
        "Add a live voice model in Settings to start a session.",
        "أضف نموذجاً للصوت المباشر من الإعدادات لبدء الجلسة.",
    ),
    MICROPHONE(
        "Allow microphone access in your device settings, then try again.",
        "اسمح بالوصول إلى الميكروفون من إعدادات الجهاز ثم أعد المحاولة.",
    ),
    CONNECTION(
        "Check your connection and voice provider, then try again.",
        "تحقّق من الاتصال ومزوّد الصوت ثم أعد المحاولة.",
    ),
    SESSION_LIMIT(
        "The session ended when it reached the time or cost limit.",
        "انتهت الجلسة عند بلوغ الحد الزمني أو حدّ التكلفة.",
    ),
}

/**
 * State-responsive Live Voice experience (T-R1-UI-08):
 * - Idle: calm, centered focus with Cobalt [KiraVoiceVisualizer], concise introduction, and Start CTA
 *   (no huge empty transcript box!).
 * - Active: compact visualizer + live state/mic/cost pills + expanded scrollable live transcript +
 *   ergonomic Interrupt & End controls.
 */
@Composable
fun VoiceScreen(
    state: VoiceScreenState,
    onStartSession: () -> Unit,
    onEndSession: () -> Unit,
    onBargeIn: () -> Unit,
    onClose: () -> Unit = {},
    onToggleMicrophone: () -> Unit = {},
    onOpenSettings: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val strings = LocalKiraStrings.current
    val isAr = LocalKiraLanguage.current == KiraLanguage.AR
    val colors = Kira.colors
    val normalizedState = state.sessionState.trim().lowercase()
    val isSpeaking = state.active && normalizedState.contains("speak")
    val connecting = normalizedState.contains("connect")
    val showExpandedTranscript = state.captionsText.isNotBlank() || (state.active && !connecting)

    val (headline, guidance, statusTone) = when {
        state.issue != null -> Triple(
            when (state.issue) {
                VoiceIssue.NEEDS_SETUP -> if (isAr) "إعداد الصوت المباشر" else "Set up live voice"
                VoiceIssue.MICROPHONE -> if (isAr) "الميكروفون غير متاح" else "Microphone unavailable"
                VoiceIssue.CONNECTION -> if (isAr) "مشكلة في الاتصال" else "Connection issue"
                VoiceIssue.SESSION_LIMIT -> if (isAr) "انتهت الجلسة" else "Session ended"
            },
            if (isAr) state.issue.arabic else state.issue.english,
            if (state.issue == VoiceIssue.SESSION_LIMIT) KiraPillTone.NEUTRAL else KiraPillTone.WARNING,
        )
        normalizedState.contains("error") || normalizedState.contains("fail") -> Triple(
            if (isAr) "مشكلة في الاتصال" else "Connection issue",
            if (isAr) "تحقّق من مزوّد الصوت في الإعدادات وحاول مجدداً." else "Check your voice provider in Settings and try again.",
            KiraPillTone.DANGER,
        )
        normalizedState.contains("reconnect") -> Triple(
            if (isAr) "إعادة الاتصال…" else "Reconnecting…",
            if (isAr) "جارٍ استعادة الجلسة الصوتية." else "Restoring your voice session.",
            KiraPillTone.WARNING,
        )
        normalizedState.contains("connect") -> Triple(
            if (isAr) "جارٍ الاتصال…" else "Connecting…",
            if (isAr) "فتح قناة صوتية آمنة." else "Opening a secure voice channel.",
            KiraPillTone.ACCENT,
        )
        normalizedState.contains("think") -> Triple(
            if (isAr) "جارٍ التفكير…" else "Thinking…",
            if (isAr) "يتم تجهيز الرد." else "Preparing a response.",
            KiraPillTone.ACCENT,
        )
        normalizedState.contains("speak") -> Triple(
            if (isAr) "يتحدث الآن" else "Speaking",
            if (isAr) "اضغط مقاطعة في أي لحظة للحديث." else "Tap Interrupt anytime to jump in.",
            KiraPillTone.ACCENT,
        )
        normalizedState.contains("pause") || normalizedState.contains("mute") -> Triple(
            if (isAr) "متوقف مؤقتاً" else "Paused",
            if (isAr) "الميكروفون مكتوم." else "Microphone is muted.",
            KiraPillTone.WARNING,
        )
        state.active || normalizedState.contains("listen") -> Triple(
            if (isAr) "أستمع إليك" else "Listening",
            if (isAr) "تحدث بشكل طبيعي. يمكنك المقاطعة أو الإنهاء بأي وقت." else "Speak naturally. Tap Interrupt or End anytime.",
            KiraPillTone.SUCCESS,
        )
        else -> Triple(
            if (isAr) "المحادثة الصوتية" else "Live voice",
            if (isAr) "تحدث مع كيرا بصوت طبيعي مع نص مباشر ومقاطعة فورية." else "Speak naturally with live captions and hands-free interruption.",
            KiraPillTone.NEUTRAL,
        )
    }

    val localizedStateBadge = when {
        !isAr -> state.sessionState.ifBlank { "Idle" }
        normalizedState.contains("listen") -> "يستمع"
        normalizedState.contains("speak") -> "يتحدث"
        normalizedState.contains("connect") -> "يتصل"
        normalizedState.contains("think") -> "يفكر"
        normalizedState.contains("error") -> "خطأ"
        else -> "غير نشط"
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(colors.surface)
            .testTag("voice.root"),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // Minimal top chrome
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                KiraCircleIconButton(
                    icon = KiraIconKind.BACK,
                    contentDescriptionText = if (isAr) "رجوع" else "Back",
                    onClick = onClose,
                    sizeDp = 34,
                    modifier = Modifier.testTag("voice.close"),
                )
                Text(
                    text = strings.voiceTitle,
                    style = Kira.typography.title,
                    color = colors.onSurface,
                )
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (state.micActive) {
                    KiraStatusPill(
                        text = if (isAr) "الميكروفون نشط" else "Mic live",
                        tone = KiraPillTone.DANGER,
                        showDot = true,
                    )
                }
                if (state.active || state.captionsText.isNotBlank()) {
                    KiraStatusPill(
                        text = state.costFormatted,
                        tone = if (state.softCapWarned) KiraPillTone.WARNING else KiraPillTone.NEUTRAL,
                        modifier = Modifier.testTag("voice.cost"),
                    )
                }
            }
        }
        KiraDivider()

        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .widthIn(max = 620.dp)
                .padding(horizontal = KiraSpacing.xl, vertical = KiraSpacing.l),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                KiraStatusPill(
                    text = localizedStateBadge,
                    tone = statusTone,
                    showDot = state.active,
                )
                Text(
                    text = state.routeLabel,
                    style = Kira.typography.caption,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            if (showExpandedTranscript) {
                // Active / populated transcript layout
                Spacer(Modifier.height(10.dp))
                KiraVoiceVisualizer(
                    active = state.active,
                    speaking = isSpeaking,
                    size = 80.dp,
                    modifier = Modifier.testTag("voice.orb"),
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = headline,
                    style = Kira.typography.title,
                    color = colors.onSurface,
                    textAlign = TextAlign.Center,
                )
                Text(
                    text = guidance,
                    style = Kira.typography.caption,
                    color = colors.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(14.dp))
                KiraCard(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .testTag("voice.captions"),
                    containerColor = colors.surfaceVariant,
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = strings.captionsLabel,
                            style = Kira.typography.caption.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.onSurfaceVariant,
                        )
                        if (state.active) {
                            KiraStatusPill(
                                text = if (isAr) "مباشر" else "Live",
                                tone = KiraPillTone.ACCENT,
                                showDot = true,
                            )
                        }
                    }
                    KiraDivider()
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = state.captionsText.ifBlank {
                                if (isAr) "تحدث الآن — سيظهر النص المباشر هنا." else "Listening — live captions will appear here as you speak."
                            },
                            style = Kira.typography.body,
                            color = if (state.captionsText.isBlank()) colors.onSurfaceVariant else colors.onSurface,
                        )
                    }
                }
            } else {
                // Calm, balanced Idle state — no oversized empty transcript panel
                Column(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    KiraVoiceVisualizer(
                        active = state.active,
                        speaking = false,
                        size = 112.dp,
                        modifier = Modifier.testTag("voice.orb"),
                    )
                    Spacer(Modifier.height(14.dp))
                    Text(
                        text = headline,
                        style = Kira.typography.display,
                        color = colors.onSurface,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = guidance,
                        style = Kira.typography.body,
                        color = colors.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.widthIn(max = 320.dp),
                    )
                }
            }

            Spacer(Modifier.height(16.dp))

            if (state.active) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    KiraCircleIconButton(
                        icon = if (state.micMuted) KiraIconKind.MUTE else KiraIconKind.MIC,
                        contentDescriptionText = if (state.micMuted) {
                            if (isAr) "تشغيل الميكروفون" else "Unmute microphone"
                        } else {
                            if (isAr) "كتم الميكروفون" else "Mute microphone"
                        },
                        onClick = onToggleMicrophone,
                        enabled = !connecting,
                        sizeDp = 48,
                        modifier = Modifier.testTag("voice.mic"),
                    )
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .kiraClickable(
                                shape = RoundedCornerShape(999.dp),
                                role = Role.Button,
                                contentDescriptionText = if (isAr) "مقاطعة" else "Interrupt",
                                enabled = isSpeaking,
                                onClick = onBargeIn,
                            )
                            .background(colors.surfaceElevated)
                            .testTag("voice.bargein")
                            .padding(horizontal = 8.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        KiraVectorIcon(kind = KiraIconKind.MUTE, tint = colors.onSurface, size = 16.dp)
                        Text(
                            text = if (isAr) "مقاطعة" else "Interrupt",
                            style = Kira.typography.label.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.onSurface,
                        )
                    }
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .kiraClickable(
                                shape = RoundedCornerShape(999.dp),
                                role = Role.Button,
                                contentDescriptionText = strings.endVoice,
                                onClick = onEndSession,
                            )
                            .background(colors.danger)
                            .testTag("voice.end")
                            .padding(horizontal = 8.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        KiraVectorIcon(kind = KiraIconKind.STOP, tint = colors.surface, size = 15.dp)
                        Text(
                            text = strings.endVoice,
                            style = Kira.typography.label.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.surface,
                        )
                    }
                }
            } else if (state.issue == VoiceIssue.NEEDS_SETUP) {
                KiraPrimaryPillButton(
                    text = strings.settingsTitle,
                    onClick = onOpenSettings,
                    modifier = Modifier.fillMaxWidth().testTag("voice.setup"),
                )
            } else {
                KiraPrimaryPillButton(
                    text = strings.startVoice,
                    icon = KiraIconKind.MIC,
                    onClick = onStartSession,
                    modifier = Modifier.fillMaxWidth().testTag("voice.start"),
                )
            }
        }
    }
}
