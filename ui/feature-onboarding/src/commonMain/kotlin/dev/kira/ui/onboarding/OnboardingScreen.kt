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
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import dev.kira.ui.designsystem.resources.Res
import dev.kira.ui.designsystem.resources.language_arabic
import dev.kira.ui.designsystem.resources.language_english
import dev.kira.ui.designsystem.resources.onboarding_choose_language
import dev.kira.ui.designsystem.resources.model_setup
import dev.kira.ui.designsystem.resources.onboarding_meet_kira
import dev.kira.ui.designsystem.resources.onboarding_models_body
import dev.kira.ui.designsystem.resources.onboarding_models_subtitle
import dev.kira.ui.designsystem.resources.onboarding_models_title
import dev.kira.ui.designsystem.resources.onboarding_private_body
import dev.kira.ui.designsystem.resources.onboarding_private_subtitle
import dev.kira.ui.designsystem.resources.onboarding_private_title
import dev.kira.ui.designsystem.theme.Kira
import dev.kira.ui.designsystem.theme.KiraSpacing
import org.jetbrains.compose.resources.stringResource

/**
 * Calm, refined skippable onboarding experience on a neutral surface (T-R1-UI-11).
 */
@Composable
fun OnboardingScreen(
    onSelectLanguage: (KiraLanguage) -> Unit,
    onComplete: () -> Unit,
    modifier: Modifier = Modifier,
    initialStep: Int = 0,
    onStepChanged: (Int) -> Unit = {},
    onSkip: () -> Unit = onComplete,
    onSetUpModel: () -> Unit = onComplete,
) {
    val strings = LocalKiraStrings.current
    val currentLang = LocalKiraLanguage.current
    val colors = Kira.colors
    var step by rememberSaveable { mutableIntStateOf(initialStep.coerceIn(0, 2)) }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(colors.surface)
            .safeDrawingPadding()
            .padding(horizontal = KiraSpacing.l)
            .testTag("onboarding.root"),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier.widthIn(max = 460.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(vertical = KiraSpacing.l),
            verticalArrangement = Arrangement.spacedBy(14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            val headline = when (step) {
                0 -> stringResource(Res.string.onboarding_meet_kira)
                1 -> stringResource(Res.string.onboarding_private_title)
                else -> stringResource(Res.string.onboarding_models_title)
            }
            val subline = when (step) {
                0 -> strings.onboardingWelcome
                1 -> stringResource(Res.string.onboarding_private_subtitle)
                else -> stringResource(Res.string.onboarding_models_subtitle)
            }

            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                KiraLogoMark(size = if (step == 0) 76.dp else 56.dp, modifier = Modifier.testTag("onboarding.brand"))
                Text(
                    text = headline,
                    modifier = Modifier.fillMaxWidth(),
                    style = Kira.typography.title,
                    color = colors.onSurface,
                    textAlign = TextAlign.Center,
                )
                Text(
                    text = subline,
                    modifier = Modifier.fillMaxWidth(),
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
                            text = stringResource(Res.string.onboarding_choose_language),
                            style = Kira.typography.caption.copy(fontWeight = FontWeight.Medium),
                            color = colors.onSurfaceVariant,
                        )
                        KiraSegmentedControl(
                            options = listOf(stringResource(Res.string.language_english), stringResource(Res.string.language_arabic)),
                            selectedIndex = if (currentLang == KiraLanguage.EN) 0 else 1,
                            onSelect = { idx -> onSelectLanguage(if (idx == 0) KiraLanguage.EN else KiraLanguage.AR) },
                            modifier = Modifier.fillMaxWidth(),
                            optionTagPrefix = "onboarding.lang",
                        )
                    }
                    1 -> Text(
                        text = stringResource(Res.string.onboarding_private_body),
                        style = Kira.typography.body,
                        color = colors.onSurface,
                    )
                    else -> Text(
                        text = stringResource(Res.string.onboarding_models_body),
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
                    text = if (step < 2) strings.onboardingContinue else stringResource(Res.string.model_setup),
                    onClick = {
                        if (step < 2) {
                            step++
                            onStepChanged(step)
                        } else {
                            onSetUpModel()
                        }
                    },
                    modifier = Modifier.fillMaxWidth().testTag(if (step < 2) "onboarding.next" else "onboarding.finish"),
                )
                KiraButton(
                    text = strings.onboardingSkip,
                    onClick = onSkip,
                    style = KiraButtonStyle.Secondary,
                    modifier = Modifier.testTag("onboarding.skip"),
                )
            }
        }
    }
}
