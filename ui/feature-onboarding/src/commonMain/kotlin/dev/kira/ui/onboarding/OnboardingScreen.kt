package dev.kira.ui.onboarding

import dev.kira.ui.designsystem.components.KiraLayers
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import dev.kira.ui.designsystem.components.KiraButton
import dev.kira.ui.designsystem.components.KiraButtonStyle
import dev.kira.ui.designsystem.components.KiraCard
import dev.kira.ui.designsystem.components.KiraCircleIconButton
import dev.kira.ui.designsystem.components.KiraIconKind
import dev.kira.ui.designsystem.components.KiraLogoMark
import dev.kira.ui.designsystem.components.KiraPrimaryPillButton
import dev.kira.ui.designsystem.components.KiraSegmentedControl
import dev.kira.ui.designsystem.components.KiraTextField
import dev.kira.ui.designsystem.components.kiraActionSemantics
import dev.kira.ui.designsystem.components.kiraClickable
import dev.kira.ui.designsystem.i18n.KiraLanguage
import dev.kira.ui.designsystem.i18n.LocalKiraLanguage
import dev.kira.ui.designsystem.i18n.LocalKiraStrings
import dev.kira.ui.designsystem.resources.Res
import dev.kira.ui.designsystem.resources.back
import dev.kira.ui.designsystem.resources.language_arabic
import dev.kira.ui.designsystem.resources.language_english
import dev.kira.ui.designsystem.resources.model_setup
import dev.kira.ui.designsystem.resources.onboarding_choose_language
import dev.kira.ui.designsystem.resources.onboarding_meet_kira
import dev.kira.ui.designsystem.resources.onboarding_models_body
import dev.kira.ui.designsystem.resources.onboarding_models_subtitle
import dev.kira.ui.designsystem.resources.onboarding_models_title
import dev.kira.ui.designsystem.resources.onboarding_private_body
import dev.kira.ui.designsystem.resources.onboarding_private_subtitle
import dev.kira.ui.designsystem.resources.onboarding_private_title
import dev.kira.ui.designsystem.resources.onboarding_quick_connect
import dev.kira.ui.designsystem.resources.onboarding_quick_connect_failed
import dev.kira.ui.designsystem.resources.onboarding_quick_connect_hint
import dev.kira.ui.designsystem.resources.onboarding_quick_key_placeholder
import dev.kira.ui.kit.theme.Kira
import dev.kira.ui.kit.theme.KiraMotion
import dev.kira.ui.kit.theme.KiraSpacing
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource

private val ProviderChipShape = RoundedCornerShape(14.dp)

/**
 * Calm, refined skippable onboarding experience on a neutral surface (T-R1-UI-11)
 * with optional 1-tap API key quick connect on the final step.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun OnboardingScreen(
    onSelectLanguage: (KiraLanguage) -> Unit,
    onComplete: () -> Unit,
    modifier: Modifier = Modifier,
    initialStep: Int = 0,
    onStepChanged: (Int) -> Unit = {},
    onSkip: () -> Unit = onComplete,
    onSetUpModel: () -> Unit = onComplete,
    onBack: (() -> Unit)? = null,
    onQuickConnect: (suspend (providerId: String, apiKey: String) -> Boolean)? = null,
) {
    val strings = LocalKiraStrings.current
    val currentLang = LocalKiraLanguage.current
    val colors = Kira.colors
    val scope = rememberCoroutineScope()
    var step by rememberSaveable { mutableIntStateOf(initialStep.coerceIn(0, 2)) }
    var selectedProvider by rememberSaveable { mutableStateOf("openai") }
    var apiKey by remember { mutableStateOf("") }
    var connecting by remember { mutableStateOf(false) }
    var connectError by remember { mutableStateOf(false) }
    DisposableEffect(Unit) {
        onDispose { apiKey = "" }
    }
    val quickProviders = remember {
        listOf(
            "openai" to "OpenAI",
            "anthropic" to "Anthropic",
            "gemini" to "Gemini",
            "opencode_go" to "OpenCode Go",
            "deepseek" to "DeepSeek",
            "openrouter" to "OpenRouter",
        )
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(KiraLayers.canvas)
            .safeDrawingPadding()
            .imePadding()
            .padding(horizontal = KiraSpacing.l)
            .testTag("onboarding.root"),
    ) {
        if (onBack != null) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = KiraSpacing.s),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                KiraCircleIconButton(
                    icon = KiraIconKind.BACK,
                    contentDescriptionText = stringResource(Res.string.back),
                    onClick = onBack,
                    sizeDp = 36,
                    modifier = Modifier.testTag("onboarding.back"),
                )
            }
        }
        Box(
            modifier = Modifier.weight(1f).fillMaxWidth(),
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
                KiraLogoMark(size = if (step == 0) 86.dp else 60.dp, modifier = Modifier.testTag("onboarding.brand"))
                Text(
                    text = headline,
                    modifier = Modifier.fillMaxWidth().semantics { heading() },
                    style = Kira.typography.display,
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
                            .width(if (idx == step) 28.dp else 7.dp)
                            .clip(RoundedCornerShape(999.dp))
                            .background(
                                if (idx == step) {
                                    colors.primary
                                } else {
                                    colors.onSurface.copy(alpha = if (colors.isDark) 0.30f else 0.22f)
                                },
                            ),
                    )
                }
            }

            KiraCard(
                containerColor = KiraLayers.card,
                borderColor = colors.borderSubtle,
            ) {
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
                    else -> {
                        Text(
                            text = stringResource(Res.string.onboarding_models_body),
                            style = Kira.typography.body,
                            color = colors.onSurface,
                        )
                        if (onQuickConnect != null) {
                            Text(
                                text = stringResource(Res.string.onboarding_quick_connect_hint),
                                style = Kira.typography.caption,
                                color = colors.onSurfaceVariant,
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                quickProviders.forEach { (id, label) ->
                                    OnboardingProviderChip(
                                        label = label,
                                        selected = selectedProvider == id,
                                        enabled = !connecting,
                                        onClick = {
                                            selectedProvider = id
                                            connectError = false
                                        },
                                        modifier = Modifier.testTag("onboarding.provider.$id"),
                                    )
                                }
                            }
                            KiraTextField(
                                value = apiKey,
                                onValueChange = {
                                    apiKey = it
                                    connectError = false
                                },
                                placeholder = stringResource(Res.string.onboarding_quick_key_placeholder),
                                password = true,
                                singleLine = true,
                                enabled = !connecting,
                                textDirection = TextDirection.Ltr,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .border(
                                        width = 1.dp,
                                        color = colors.outline.copy(alpha = 0.35f),
                                        shape = RoundedCornerShape(12.dp),
                                    ),
                                inputModifier = Modifier.testTag("onboarding.quick.key"),
                            )
                            if (connectError) {
                                Text(
                                    text = stringResource(Res.string.onboarding_quick_connect_failed),
                                    style = Kira.typography.caption,
                                    color = colors.danger,
                                    modifier = Modifier.testTag("onboarding.quick.error"),
                                )
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(4.dp))

            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                val hasQuickKey = step >= 2 && onQuickConnect != null && apiKey.trim().isNotEmpty()
                KiraPrimaryPillButton(
                    text = when {
                        step < 2 -> strings.onboardingContinue
                        hasQuickKey -> stringResource(Res.string.onboarding_quick_connect)
                        else -> stringResource(Res.string.model_setup)
                    },
                    enabled = !connecting,
                    onClick = {
                        when {
                            step < 2 -> {
                                step++
                                onStepChanged(step)
                            }
                            hasQuickKey -> {
                                if (!connecting) {
                                    connecting = true
                                    connectError = false
                                    val trimmedKey = apiKey.trim()
                                    scope.launch {
                                        var ok = false
                                        try {
                                            ok = onQuickConnect.invoke(selectedProvider, trimmedKey)
                                        } catch (ce: CancellationException) {
                                            throw ce
                                        } catch (_: Exception) {
                                            ok = false
                                        } finally {
                                            connecting = false
                                        }
                                        if (ok) {
                                            apiKey = ""
                                            onComplete()
                                        } else {
                                            connectError = true
                                        }
                                    }
                                }
                            }
                            else -> onSetUpModel()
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
}

@Composable
private fun OnboardingProviderChip(
    label: String,
    selected: Boolean,
    enabled: Boolean = true,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = Kira.colors
    val bg by animateColorAsState(
        targetValue = if (selected) colors.navPill else colors.surfaceVariant,
        animationSpec = tween(KiraMotion.SHORT_MS, easing = KiraMotion.EasingStandard),
        label = "onboarding-chip-bg",
    )
    val fg by animateColorAsState(
        targetValue = if (selected) colors.onNavPill else colors.onSurface,
        animationSpec = tween(KiraMotion.SHORT_MS, easing = KiraMotion.EasingStandard),
        label = "onboarding-chip-fg",
    )
    Box(
        modifier = modifier
            .kiraActionSemantics(label, Role.Button, selectedState = selected, enabled = enabled, onClick = onClick)
            .kiraClickable(shape = ProviderChipShape, role = Role.Button, enabled = enabled, onClick = onClick)
            .heightIn(min = 48.dp)
            .padding(vertical = 5.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier = Modifier
                .clip(ProviderChipShape)
                .background(bg, ProviderChipShape)
                .then(
                    if (selected) {
                        Modifier
                    } else {
                        Modifier.border(
                            width = 1.dp,
                            color = colors.outline.copy(alpha = 0.35f),
                            shape = ProviderChipShape,
                        )
                    },
                )
                .padding(horizontal = 11.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = label,
                style = Kira.typography.caption.copy(fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium),
                color = fg.copy(alpha = if (enabled) 1f else 0.55f),
                modifier = Modifier.clearAndSetSemantics {},
            )
        }
    }
}
