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
import dev.kira.ui.designsystem.components.KiraButton
import dev.kira.ui.designsystem.components.KiraButtonStyle
import dev.kira.ui.designsystem.components.KiraCard
import dev.kira.ui.designsystem.components.KiraLogoMark
import dev.kira.ui.designsystem.components.KiraPrimaryPillButton
import dev.kira.ui.designsystem.components.KiraSegmentedControl
import dev.kira.ui.designsystem.i18n.KiraLanguage
import dev.kira.ui.designsystem.i18n.LocalKiraLanguage
import dev.kira.ui.designsystem.i18n.LocalKiraStrings
import dev.kira.ui.designsystem.theme.Kira
import dev.kira.ui.designsystem.theme.KiraSpacing

/**
 * Calm, refined skippable onboarding experience on a neutral surface (T-R1-UI-11).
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

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(colors.surface)
            .padding(KiraSpacing.xl)
            .testTag("onboarding.root"),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().widthIn(max = 460.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            KiraLogoMark(size = 44.dp)

            val headline = when (step) {
                0 -> "Meet Kira"
                1 -> "Private by default"
                else -> "Bring your models"
            }
            val subline = when (step) {
                0 -> strings.onboardingWelcome
                1 -> "Everything stays encrypted on your device."
                else -> "Connect cloud providers or a local server."
            }

            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = headline,
                    style = Kira.typography.display,
                    color = colors.onSurface,
                    textAlign = TextAlign.Center,
                )
                Text(
                    text = subline,
                    style = Kira.typography.body,
                    color = colors.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                repeat(3) { idx ->
                    Box(
                        modifier = Modifier
                            .height(5.dp)
                            .width(if (idx == step) 20.dp else 5.dp)
                            .clip(RoundedCornerShape(999.dp))
                            .background(if (idx == step) colors.primary else colors.borderSubtle),
                    )
                }
            }

            KiraCard(containerColor = colors.surfaceVariant) {
                when (step) {
                    0 -> {
                        Text(
                            text = "Choose your language / اختر لغتك",
                            style = Kira.typography.caption.copy(fontWeight = FontWeight.Medium),
                            color = colors.onSurfaceVariant,
                        )
                        KiraSegmentedControl(
                            options = listOf("English", "العربية"),
                            selectedIndex = if (currentLang == KiraLanguage.EN) 0 else 1,
                            onSelect = { idx -> onSelectLanguage(if (idx == 0) KiraLanguage.EN else KiraLanguage.AR) },
                            modifier = Modifier.fillMaxWidth(),
                            optionTagPrefix = "onboarding.lang",
                        )
                    }
                    1 -> Text(
                        text = "Your chats, saved memories, and attachments stay encrypted on your device. Kira only connects to providers, tools, and workspaces you explicitly add.",
                        style = Kira.typography.body,
                        color = colors.onSurface,
                    )
                    else -> Text(
                        text = "Use OpenAI, Anthropic, Gemini, OpenRouter, or a local Ollama / llama.cpp server. You can skip this now and set up models anytime in Settings.",
                        style = Kira.typography.body,
                        color = colors.onSurface,
                    )
                }
            }

            Spacer(Modifier.height(4.dp))

            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                KiraPrimaryPillButton(
                    text = if (step < 2) strings.onboardingContinue else "Get started",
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
