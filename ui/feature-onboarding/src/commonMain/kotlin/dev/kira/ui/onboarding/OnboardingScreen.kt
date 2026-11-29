package dev.kira.ui.onboarding

import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.kira.ui.designsystem.components.KiraAtmosphericCanvas
import dev.kira.ui.designsystem.components.KiraAuraOrb
import dev.kira.ui.designsystem.components.KiraButton
import dev.kira.ui.designsystem.components.KiraButtonStyle
import dev.kira.ui.designsystem.components.KiraCard
import dev.kira.ui.designsystem.components.KiraHeroPillButton
import dev.kira.ui.designsystem.components.KiraSegmentedControl
import dev.kira.ui.designsystem.i18n.KiraLanguage
import dev.kira.ui.designsystem.i18n.LocalKiraLanguage
import dev.kira.ui.designsystem.i18n.LocalKiraStrings
import dev.kira.ui.designsystem.theme.Kira
import dev.kira.ui.designsystem.theme.KiraSpacing

/**
 * Skippable, resumable atmospheric first-run onboarding flow inspired by Images 1 & 2 (T-R1-UI-11).
 */
@Composable
fun OnboardingScreen(
    onSelectLanguage: (KiraLanguage) -> Unit,
    onComplete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val strings = LocalKiraStrings.current
    val currentLang = LocalKiraLanguage.current
    val colors = Kira.colors
    var step by rememberSaveable { mutableIntStateOf(0) }

    KiraAtmosphericCanvas(
        modifier = modifier.testTag("onboarding.root"),
        centerGlow = true,
    ) {
        Box(
            modifier = Modifier.fillMaxSize().padding(KiraSpacing.xl),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().widthIn(max = 500.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                KiraAuraOrb(size = 112.dp, active = true, showRings = true)

                val headline = when (step) {
                    0 -> "Meet Kira"
                    1 -> "Local-first privacy"
                    else -> "Bring your models"
                }
                val accentLine = when (step) {
                    0 -> "Your private AI assistant"
                    1 -> "Encrypted on your device"
                    else -> "API keys, OpenRouter or LAN"
                }
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = headline,
                        style = Kira.typography.display.copy(fontSize = 30.sp, fontWeight = FontWeight.Bold),
                        color = colors.onSurface,
                        textAlign = TextAlign.Center,
                    )
                    Text(
                        text = accentLine,
                        style = Kira.typography.title.copy(fontSize = 20.sp, fontWeight = FontWeight.Medium),
                        color = if (colors.isDark) colors.accent else colors.primary,
                        textAlign = TextAlign.Center,
                    )
                }

                // Animated-style pill pagination dots (Image 1)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    repeat(3) { idx ->
                        Box(
                            modifier = Modifier
                                .height(6.dp)
                                .width(if (idx == step) 22.dp else 6.dp)
                                .clip(RoundedCornerShape(999.dp))
                                .background(if (idx == step) colors.ctaSurface else colors.outline.copy(alpha = 0.40f)),
                        )
                    }
                }

                when (step) {
                    0 -> KiraCard {
                        Text(strings.onboardingWelcome, style = Kira.typography.body, color = colors.onSurface)
                        Text("Choose your language / اختر لغتك", style = Kira.typography.caption, color = colors.onSurfaceVariant)
                        KiraSegmentedControl(
                            options = listOf("English", "العربية"),
                            selectedIndex = if (currentLang == KiraLanguage.EN) 0 else 1,
                            onSelect = { idx -> onSelectLanguage(if (idx == 0) KiraLanguage.EN else KiraLanguage.AR) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    1 -> KiraCard {
                        Text(
                            "Your conversations, memories, and attachments are encrypted locally with hardware-backed keys. " +
                                "Kira connects only to providers, MCP servers, and T3 machines you explicitly approve.",
                            style = Kira.typography.body,
                            color = colors.onSurfaceVariant,
                        )
                    }
                    else -> KiraCard {
                        Text(
                            "Connect OpenAI, Anthropic, Gemini, OpenRouter PKCE, or a local Ollama / llama.cpp server. " +
                                "You can skip now and configure providers anytime in Settings.",
                            style = Kira.typography.body,
                            color = colors.onSurfaceVariant,
                        )
                    }
                }

                Spacer(Modifier.height(4.dp))

                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    KiraHeroPillButton(
                        text = if (step < 2) strings.onboardingContinue else "Get Started",
                        onClick = { if (step < 2) step++ else onComplete() },
                        modifier = Modifier.fillMaxWidth().testTag(if (step < 2) "onboarding.next" else "onboarding.finish"),
                    )
                    KiraButton(
                        text = strings.onboardingSkip,
                        onClick = onComplete,
                        style = KiraButtonStyle.Secondary,
                        modifier = Modifier.fillMaxWidth().testTag("onboarding.skip"),
                    )
                }
            }
        }
    }
}
