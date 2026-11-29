package dev.kira.ui.voice

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.kira.ui.designsystem.components.KiraAuraOrb
import dev.kira.ui.designsystem.components.KiraCard
import dev.kira.ui.designsystem.components.KiraCircleIconButton
import dev.kira.ui.designsystem.components.KiraIconKind
import dev.kira.ui.designsystem.components.KiraPillTone
import dev.kira.ui.designsystem.components.KiraStatusPill
import dev.kira.ui.designsystem.components.KiraVectorIcon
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
)

/**
 * Flagship Live Voice screen directly inspired by modern ambient orb voice assistants (T-R1-UI-08):
 * - Large glowing 3D iridescent [KiraAuraOrb] with concentric sonar rings, orbiting light beads, and
 *   centered live equalizer bars.
 * - Bold editorial status & calm guidance text.
 * - Floating glass live-caption card.
 * - Wide floating glass action capsule ("Tap to talk" / "Tap to stop") with glowing primary control.
 */
@Composable
fun VoiceScreen(
    state: VoiceScreenState,
    onStartSession: () -> Unit,
    onEndSession: () -> Unit,
    onBargeIn: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val strings = LocalKiraStrings.current
    val colors = Kira.colors

    Box(
        modifier = modifier.fillMaxSize().testTag("voice.root"),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 640.dp)
                .padding(horizontal = KiraSpacing.xl, vertical = KiraSpacing.m),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // Clean centered header + session pills
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = strings.voiceTitle,
                    style = Kira.typography.title.copy(fontWeight = FontWeight.Bold),
                    color = colors.onSurface,
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    KiraStatusPill(
                        text = state.routeLabel,
                        tone = if (state.active) KiraPillTone.ACCENT else KiraPillTone.NEUTRAL,
                        showDot = state.active,
                    )
                    if (state.micActive) {
                        KiraStatusPill("Mic live", tone = KiraPillTone.DANGER, showDot = true)
                    }
                    KiraStatusPill(
                        text = state.costFormatted,
                        tone = if (state.softCapWarned) KiraPillTone.WARNING else KiraPillTone.NEUTRAL,
                        modifier = Modifier.testTag("voice.cost"),
                    )
                }
            }

            // Centered hero orb + status + captions
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Spacer(Modifier.height(10.dp))

                KiraAuraOrb(
                    size = 136.dp,
                    active = state.active,
                    showWaveform = true,
                    showRings = true,
                    modifier = Modifier.testTag("voice.orb"),
                )

                Spacer(Modifier.height(14.dp))

                Text(
                    text = if (state.active) "${state.sessionState}..." else "Ready to listen",
                    style = Kira.typography.display.copy(
                        fontSize = 26.sp,
                        fontWeight = FontWeight.Bold,
                    ),
                    color = colors.onSurface,
                    textAlign = TextAlign.Center,
                )

                Spacer(Modifier.height(6.dp))

                Text(
                    text = if (state.active) {
                        "I'm listening. You can talk naturally or interrupt anytime."
                    } else {
                        "Private full-duplex live voice with hardware echo cancellation."
                    },
                    style = Kira.typography.body,
                    color = colors.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.widthIn(max = 320.dp),
                )

                Spacer(Modifier.height(20.dp))

                // Floating glass live captions card
                KiraCard(
                    modifier = Modifier.fillMaxWidth().testTag("voice.captions"),
                    containerColor = if (colors.isDark) {
                        colors.surfaceVariant.copy(alpha = 0.78f)
                    } else {
                        colors.surfaceElevated.copy(alpha = 0.92f)
                    },
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        KiraVectorIcon(kind = KiraIconKind.CHAT, tint = colors.primary, size = 15.dp)
                        Text(
                            text = strings.captionsLabel,
                            style = Kira.typography.caption.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.onSurfaceVariant,
                        )
                    }
                    Text(
                        text = state.captionsText.ifBlank {
                            "Live transcript appears here as you speak. External write tools still require your approval."
                        },
                        style = Kira.typography.body,
                        color = colors.onSurface,
                    )
                }

                Spacer(Modifier.height(12.dp))
            }

            // Wide floating glass control bar (Images 4 & 5 signature "Tap to stop" / "Tap to start" pill)
            Row(
                modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (state.active) {
                    KiraCircleIconButton(
                        icon = KiraIconKind.VOICE,
                        contentDescriptionText = "Interrupt",
                        onClick = onBargeIn,
                        active = true,
                        sizeDp = 54,
                        modifier = Modifier.testTag("voice.bargein"),
                    )
                }

                val actionLabel = if (state.active) "Tap to stop" else strings.startVoice
                val actionTag = if (state.active) "voice.end" else "voice.start"
                val onAction = if (state.active) onEndSession else onStartSession

                Surface(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(999.dp))
                        .clickable(onClick = onAction)
                        .semantics { role = Role.Button; contentDescription = actionLabel }
                        .testTag(actionTag),
                    shape = RoundedCornerShape(999.dp),
                    color = if (colors.isDark) colors.surfaceElevated.copy(alpha = 0.92f) else colors.surfaceElevated,
                    border = BorderStroke(
                        1.dp,
                        if (state.active) colors.danger.copy(alpha = 0.35f) else colors.primary.copy(alpha = 0.35f),
                    ),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 24.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = actionLabel,
                            style = Kira.typography.label.copy(
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold,
                            ),
                            color = if (state.active) colors.danger else colors.primary,
                        )
                        Box(
                            modifier = Modifier
                                .size(44.dp)
                                .clip(CircleShape)
                                .background(
                                    if (state.active) {
                                        Brush.linearGradient(listOf(colors.danger, colors.primary))
                                    } else {
                                        Brush.linearGradient(listOf(colors.glowPrimary, colors.glowSecondary))
                                    },
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            KiraVectorIcon(
                                kind = if (state.active) KiraIconKind.STOP else KiraIconKind.MIC,
                                tint = Color.White,
                                size = 19.dp,
                            )
                        }
                    }
                }
            }
        }
    }
}
