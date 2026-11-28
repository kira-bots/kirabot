package dev.kira.ui.onboarding

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.unit.dp
import dev.kira.ui.designsystem.components.KiraButton
import dev.kira.ui.designsystem.components.KiraButtonStyle
import dev.kira.ui.designsystem.components.KiraCard
import dev.kira.ui.designsystem.components.KiraLogoMark
import dev.kira.ui.designsystem.components.KiraSegmentedControl
import dev.kira.ui.designsystem.i18n.KiraLanguage
import dev.kira.ui.designsystem.i18n.LocalKiraLanguage
import dev.kira.ui.designsystem.i18n.LocalKiraStrings
import dev.kira.ui.designsystem.theme.Kira
import dev.kira.ui.designsystem.theme.KiraSpacing

/**
 * Skippable, resumable first-run onboarding flow (T-R1-UI-11, AT-ONBOARD-01).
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

    Box(
        modifier = modifier.fillMaxSize().background(Kira.colors.surface).padding(KiraSpacing.xl).testTag("onboarding.root"),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().widthIn(max = 520.dp),
            verticalArrangement = Arrangement.spacedBy(KiraSpacing.l),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            KiraLogoMark(size = 52.dp)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                repeat(3) { idx ->
                    Box(
                        modifier = Modifier
                            .size(if (idx == step) 10.dp else 7.dp)
                            .clip(CircleShape)
                            .background(if (idx == step) Kira.colors.primary else Kira.colors.outline.copy(alpha = 0.35f)),
                    )
                }
            }
            when (step) {
                0 -> KiraCard(containerColor = Kira.colors.surfaceElevated) {
                    Text(strings.onboardingWelcome, style = Kira.typography.title, color = Kira.colors.onSurface)
                    Text("Choose your language / اختر لغتك", style = Kira.typography.body, color = Kira.colors.onSurfaceVariant)
                    KiraSegmentedControl(
                        options = listOf("English", "العربية"),
                        selectedIndex = if (currentLang == KiraLanguage.EN) 0 else 1,
                        onSelect = { idx -> onSelectLanguage(if (idx == 0) KiraLanguage.EN else KiraLanguage.AR) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                1 -> KiraCard(containerColor = Kira.colors.surfaceElevated) {
                    Text("Local-first privacy", style = Kira.typography.title, color = Kira.colors.onSurface)
                    Text(
                        "Your conversations, memories, and attachments are encrypted on your device. " +
                            "Kira connects only to providers, MCP servers, and T3 machines you explicitly add.",
                        style = Kira.typography.body,
                        color = Kira.colors.onSurfaceVariant,
                    )
                }
                else -> KiraCard(containerColor = Kira.colors.surfaceElevated) {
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
}
