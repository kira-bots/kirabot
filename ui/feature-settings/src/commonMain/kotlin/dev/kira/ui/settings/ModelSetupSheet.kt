package dev.kira.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import dev.kira.ui.designsystem.components.KiraButton
import dev.kira.ui.designsystem.components.KiraButtonStyle
import dev.kira.ui.designsystem.components.KiraCircleIconButton
import dev.kira.ui.designsystem.components.KiraErrorBanner
import dev.kira.ui.designsystem.components.KiraIconKind
import dev.kira.ui.designsystem.components.KiraMenu
import dev.kira.ui.designsystem.components.KiraMenuItem
import dev.kira.ui.designsystem.components.KiraSheet
import dev.kira.ui.designsystem.components.KiraTextField
import dev.kira.ui.designsystem.components.KiraVectorIcon
import dev.kira.ui.designsystem.components.kiraClickable
import dev.kira.ui.designsystem.resources.Res
import dev.kira.ui.designsystem.resources.cancel
import dev.kira.ui.designsystem.resources.change_provider
import dev.kira.ui.designsystem.resources.chat_model_id
import dev.kira.ui.designsystem.resources.close
import dev.kira.ui.designsystem.resources.connect_a_model_provider
import dev.kira.ui.designsystem.resources.couldn_t_save_the_provider_check
import dev.kira.ui.designsystem.resources.live_voice_model_id_optional
import dev.kira.ui.designsystem.resources.model_api_key
import dev.kira.ui.designsystem.resources.model_api_key_optional
import dev.kira.ui.designsystem.resources.model_setup_transcription
import dev.kira.ui.designsystem.resources.save_provider
import dev.kira.ui.designsystem.resources.server_base_url
import dev.kira.ui.designsystem.resources.your_api_key_is_stored_in
import dev.kira.ui.kit.theme.Kira
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource

enum class ModelProvider(val label: String, val supportsLiveVoice: Boolean = false) {
    OPENAI("OpenAI", supportsLiveVoice = true),
    GEMINI("Gemini", supportsLiveVoice = true),
    OPENCODE_GO("OpenCode Go"),
    ANTHROPIC("Anthropic"),
    DEEPSEEK("DeepSeek"),
    OPENROUTER("OpenRouter"),
    COMPATIBLE("OpenAI-compatible"),
}

@Immutable
class ModelSetupInput(
    val provider: ModelProvider,
    val endpoint: String,
    val apiKey: String,
    val modelId: String,
    val liveModelId: String,
    /** A model that turns voice messages into text; blank lets Kira choose (T-R1-VOICE-03). */
    val transcriptionModelId: String = "",
)

private val modelIdKeyboard = KeyboardOptions(
    capitalization = KeyboardCapitalization.None,
    autoCorrectEnabled = false,
    keyboardType = KeyboardType.Ascii,
)

/** Provider setup form. The chat model picker opens it with the provider the user wants to set up. */
@Composable
fun ModelSetupSheet(
    onSave: suspend (ModelSetupInput) -> Boolean,
    onDismiss: () -> Unit,
    initialProvider: ModelProvider = ModelProvider.OPENAI,
    initialEndpoint: String = "",
) {
    val scope = rememberCoroutineScope()
    var provider by remember { mutableStateOf(initialProvider) }
    var endpoint by remember { mutableStateOf(initialEndpoint) }
    var apiKey by remember { mutableStateOf("") }
    var modelId by remember {
        mutableStateOf(if (initialProvider == ModelProvider.OPENCODE_GO) "deepseek-v4.1-flash" else "")
    }
    var liveModelId by remember { mutableStateOf("") }
    var transcriptionModelId by remember { mutableStateOf("") }
    var showProviders by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var saved by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val compatible = provider == ModelProvider.COMPATIBLE
    val canSave = modelId.isNotBlank() && (if (compatible) endpoint.isNotBlank() else apiKey.isNotBlank())

    DisposableEffect(Unit) {
        onDispose { apiKey = "" }
    }

    KiraSheet(
        onDismiss = onDismiss,
        canDismiss = !saving || saved,
        modifier = Modifier.testTag("model.setup.sheet"),
    ) { close ->
        Column(
            modifier = Modifier.imePadding().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = stringResource(Res.string.connect_a_model_provider),
                        style = Kira.typography.title,
                        color = Kira.colors.onSurface,
                        modifier = Modifier.semantics { heading() },
                    )
                    Text(
                        text = stringResource(Res.string.your_api_key_is_stored_in),
                        style = Kira.typography.caption,
                        color = Kira.colors.onSurfaceVariant,
                    )
                }
                KiraCircleIconButton(
                    icon = KiraIconKind.CLOSE,
                    contentDescriptionText = stringResource(Res.string.close),
                    onClick = close,
                    enabled = !saving,
                    sizeDp = 34,
                )
            }
            Box(Modifier.fillMaxWidth()) {
                val selectorShape = RoundedCornerShape(12.dp)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(selectorShape)
                        .background(Kira.colors.surfaceVariant)
                        .border(1.dp, Kira.colors.outline.copy(alpha = 0.35f), selectorShape)
                        .kiraClickable(
                            shape = selectorShape,
                            role = Role.Button,
                            enabled = !saving,
                            onClick = { showProviders = true },
                        )
                        .heightIn(min = 52.dp)
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                        .testTag("model.provider"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = provider.label,
                            style = Kira.typography.body.copy(fontWeight = FontWeight.Medium),
                            color = Kira.colors.onSurface,
                        )
                        Text(
                            text = stringResource(Res.string.change_provider),
                            style = Kira.typography.caption,
                            color = Kira.colors.onSurfaceVariant,
                        )
                    }
                    KiraVectorIcon(
                        kind = KiraIconKind.CHEVRON_DOWN,
                        tint = Kira.colors.onSurfaceVariant,
                        size = 16.dp,
                    )
                }
                if (showProviders) {
                    KiraMenu(
                        expanded = true,
                        onDismiss = { showProviders = false },
                        items = ModelProvider.entries.map { item ->
                            KiraMenuItem(item.label, testTag = "model.provider.${item.name.lowercase()}", onClick = {
                                provider = item
                                endpoint = ""
                                apiKey = ""
                                modelId = if (item == ModelProvider.OPENCODE_GO) "deepseek-v4.1-flash" else ""
                                liveModelId = ""
                                transcriptionModelId = ""
                                failed = false
                            })
                        },
                    )
                }
            }
            if (compatible) {
                KiraTextField(
                    value = endpoint,
                    onValueChange = { endpoint = it },
                    placeholder = stringResource(Res.string.server_base_url),
                    singleLine = true,
                    enabled = !saving,
                    inputModifier = Modifier.testTag("model.endpoint"),
                    keyboardOptions = modelIdKeyboard.copy(keyboardType = KeyboardType.Uri),
                    textDirection = TextDirection.Ltr,
                )
            }
            KiraTextField(
                value = apiKey,
                onValueChange = { apiKey = it },
                placeholder = if (compatible) {
                    stringResource(Res.string.model_api_key_optional)
                } else {
                    stringResource(Res.string.model_api_key)
                },
                singleLine = true,
                enabled = !saving,
                password = true,
                inputModifier = Modifier.testTag("model.key"),
                textDirection = TextDirection.Ltr,
            )
            KiraTextField(
                value = modelId,
                onValueChange = { modelId = it },
                placeholder = stringResource(Res.string.chat_model_id),
                singleLine = true,
                enabled = !saving,
                inputModifier = Modifier.testTag("model.id"),
                keyboardOptions = modelIdKeyboard,
                textDirection = TextDirection.Ltr,
            )
            if (provider.supportsLiveVoice) {
                KiraTextField(
                    value = liveModelId,
                    onValueChange = { liveModelId = it },
                    placeholder = stringResource(Res.string.live_voice_model_id_optional),
                    singleLine = true,
                    enabled = !saving,
                    inputModifier = Modifier.testTag("model.voice"),
                    keyboardOptions = modelIdKeyboard,
                    textDirection = TextDirection.Ltr,
                )
            }
            // Gemini models read audio directly; OpenAI-style servers take a dedicated transcription model.
            if (provider == ModelProvider.OPENAI || compatible) {
                KiraTextField(
                    value = transcriptionModelId,
                    onValueChange = { transcriptionModelId = it },
                    placeholder = stringResource(Res.string.model_setup_transcription),
                    singleLine = true,
                    enabled = !saving,
                    inputModifier = Modifier.testTag("model.transcription"),
                    keyboardOptions = modelIdKeyboard,
                    textDirection = TextDirection.Ltr,
                )
            }
            if (failed) {
                KiraErrorBanner(
                    message = stringResource(Res.string.couldn_t_save_the_provider_check),
                )
            }
            Spacer(Modifier.height(2.dp))
            KiraButton(
                text = stringResource(Res.string.save_provider),
                enabled = canSave && !saving,
                busy = saving,
                modifier = Modifier.fillMaxWidth().heightIn(min = 42.dp).testTag("model.save"),
                onClick = {
                    if (!saving) {
                        saving = true
                        failed = false
                        scope.launch {
                            var savedOk = false
                            try {
                                savedOk = onSave(
                                    ModelSetupInput(
                                        provider,
                                        endpoint.trim(),
                                        apiKey,
                                        modelId.trim(),
                                        liveModelId.trim(),
                                        transcriptionModelId.trim(),
                                    ),
                                )
                                if (savedOk) {
                                    saved = true
                                    apiKey = ""
                                    close()
                                } else {
                                    failed = true
                                }
                            } catch (ce: CancellationException) {
                                throw ce
                            } catch (_: Exception) {
                                failed = true
                            } finally {
                                if (!savedOk) saving = false
                            }
                        }
                    }
                },
            )
            KiraButton(
                text = stringResource(Res.string.cancel),
                onClick = close,
                enabled = !saving,
                style = KiraButtonStyle.Secondary,
                modifier = Modifier.fillMaxWidth().heightIn(min = 42.dp).testTag("model.cancel"),
            )
        }
    }
}
