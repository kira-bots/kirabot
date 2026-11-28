package dev.kira.ui.onboarding

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import dev.kira.ui.designsystem.components.KiraButton
import dev.kira.ui.designsystem.components.KiraButtonStyle
import dev.kira.ui.designsystem.components.KiraCard
import dev.kira.ui.designsystem.components.KiraChip
import dev.kira.ui.designsystem.components.KiraSectionHeader
import dev.kira.ui.designsystem.i18n.KiraLanguage
import dev.kira.ui.designsystem.i18n.LocalKiraLanguage
import dev.kira.ui.designsystem.i18n.LocalKiraStrings
import dev.kira.ui.designsystem.theme.Kira
import dev.kira.ui.designsystem.theme.KiraSpacing

/**
 * Skippable, resumable first-run onboarding flow: language (EN/AR), privacy & egress transparency,
 * provider choice (BYOK / OpenRouter PKCE / Local server), and first prompt (T-R1-UI-11, AT-ONBOARD-01).
 */
@Composable
fun OnboardingScreen(
    onSelectLanguage: (KiraLanguage) -> Unit,
    onComplete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val strings = LocalKiraStrings.current
    val currentLang = LocalKiraLanguage.current
    var step by rememberSaveable { mutableIntStateOf(0) }

    Column(
        modifier = modifier.fillMaxSize().padding(KiraSpacing.xl).testTag("onboarding.root"),
        verticalArrangement = Arrangement.spacedBy(KiraSpacing.l),
    ) {
        KiraSectionHeader(strings.appName, subtitle = "Step ${step + 1} of 3")
        when (step) {
            0 -> KiraCard {
                Text(strings.onboardingWelcome, style = Kira.typography.title, color = Kira.colors.onSurface)
                Text("Choose your language / اختر لغتك", style = Kira.typography.body, color = Kira.colors.onSurfaceVariant)
                Row(horizontalArrangement = Arrangement.spacedBy(KiraSpacing.s)) {
                    KiraChip("English", currentLang == KiraLanguage.EN, { onSelectLanguage(KiraLanguage.EN) })
                    KiraChip("العربية", currentLang == KiraLanguage.AR, { onSelectLanguage(KiraLanguage.AR) })
                }
            }
            1 -> KiraCard {
                Text("Local-first privacy", style = Kira.typography.title, color = Kira.colors.onSurface)
                Text(
                    "Your conversations, memories, and attachments are encrypted on your device. " +
                        "Kira connects only to providers, MCP servers, and T3 machines you explicitly add.",
                    style = Kira.typography.body,
                    color = Kira.colors.onSurfaceVariant,
                )
            }
            else -> KiraCard {
                Text("Connect a provider", style = Kira.typography.title, color = Kira.colors.onSurface)
                Text(
                    "Bring your own API key (OpenAI, Anthropic, Gemini), sign in with OpenRouter PKCE, " +
                        "or point Kira at a local Ollama / llama.cpp server. You can also skip and configure later in Settings.",
                    style = Kira.typography.body,
                    color = Kira.colors.onSurfaceVariant,
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            KiraButton(strings.onboardingSkip, onClick = onComplete, style = KiraButtonStyle.Secondary, modifier = Modifier.testTag("onboarding.skip"))
            if (step < 2) {
                KiraButton(strings.onboardingContinue, onClick = { step++ }, modifier = Modifier.testTag("onboarding.next"))
            } else {
                KiraButton(strings.onboardingContinue, onClick = onComplete, modifier = Modifier.testTag("onboarding.finish"))
            }
        }
    }
}
