package dev.kira.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import dev.kira.ui.designsystem.components.KiraButton
import dev.kira.ui.designsystem.components.KiraErrorBanner
import dev.kira.ui.designsystem.components.KiraListRow
import dev.kira.ui.designsystem.components.KiraMenu
import dev.kira.ui.designsystem.components.KiraMenuItem
import dev.kira.ui.designsystem.components.KiraSectionHeader
import dev.kira.ui.designsystem.components.KiraSheet
import dev.kira.ui.designsystem.components.KiraTextField
import dev.kira.ui.designsystem.i18n.LocalKiraLanguage
import kotlinx.coroutines.launch

enum class ModelProvider(val label: String, val supportsLiveVoice: Boolean = false) {
    OPENAI("OpenAI", supportsLiveVoice = true),
    GEMINI("Gemini", supportsLiveVoice = true),
    ANTHROPIC("Anthropic"),
    COMPATIBLE("OpenAI-compatible"),
}

class ModelSetupInput(
    val provider: ModelProvider,
    val endpoint: String,
    val apiKey: String,
    val modelId: String,
    val liveModelId: String,
)

@Composable
internal fun ModelSetupSheet(
    onSave: suspend (ModelSetupInput) -> Boolean,
    onDismiss: () -> Unit,
) {
    val isAr = LocalKiraLanguage.current.isRtl
    val scope = rememberCoroutineScope()
    var provider by remember { mutableStateOf(ModelProvider.OPENAI) }
    var endpoint by remember { mutableStateOf("") }
    var apiKey by remember { mutableStateOf("") }
    var modelId by remember { mutableStateOf("") }
    var liveModelId by remember { mutableStateOf("") }
    var showProviders by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val compatible = provider == ModelProvider.COMPATIBLE
    val canSave = modelId.isNotBlank() && (if (compatible) endpoint.isNotBlank() else apiKey.isNotBlank())

    KiraSheet(onDismiss = { if (!saving) onDismiss() }) { close ->
        Column(
            modifier = Modifier.imePadding().verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            KiraSectionHeader(
                title = if (isAr) "ربط مزوّد نموذج" else "Connect a model provider",
                subtitle = if (isAr) "يُحفظ مفتاح الواجهة في مخزن مفاتيح الجهاز." else "Your API key is stored in the device keychain.",
            )
            Box(Modifier.fillMaxWidth()) {
                KiraListRow(
                    title = provider.label,
                    subtitle = if (isAr) "تغيير المزوّد" else "Change provider",
                    onClick = { if (!saving) showProviders = true },
                    modifier = Modifier.testTag("model.provider"),
                )
                KiraMenu(
                    expanded = showProviders,
                    onDismiss = { showProviders = false },
                    items = ModelProvider.entries.map { item ->
                        KiraMenuItem(item.label, testTag = "model.provider.${item.name.lowercase()}", onClick = {
                            provider = item
                            endpoint = ""
                            apiKey = ""
                            modelId = ""
                            liveModelId = ""
                            failed = false
                        })
                    },
                )
            }
            if (compatible) {
                KiraTextField(
                    value = endpoint,
                    onValueChange = { endpoint = it },
                    placeholder = if (isAr) "عنوان الخادم الأساسي" else "Server base URL",
                    singleLine = true,
                    enabled = !saving,
                    inputModifier = Modifier.testTag("model.endpoint"),
                    textDirection = TextDirection.Ltr,
                )
            }
            KiraTextField(
                value = apiKey,
                onValueChange = { apiKey = it },
                placeholder = when {
                    compatible && isAr -> "مفتاح API (اختياري)"
                    compatible -> "API key (optional)"
                    isAr -> "مفتاح API"
                    else -> "API key"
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
                placeholder = if (isAr) "معرّف نموذج المحادثة" else "Chat model ID",
                singleLine = true,
                enabled = !saving,
                inputModifier = Modifier.testTag("model.id"),
                textDirection = TextDirection.Ltr,
            )
            if (provider.supportsLiveVoice) {
                KiraTextField(
                    value = liveModelId,
                    onValueChange = { liveModelId = it },
                    placeholder = if (isAr) "معرّف نموذج الصوت المباشر (اختياري)" else "Live voice model ID (optional)",
                    singleLine = true,
                    enabled = !saving,
                    inputModifier = Modifier.testTag("model.voice"),
                    textDirection = TextDirection.Ltr,
                )
            }
            if (failed) {
                KiraErrorBanner(
                    message = if (isAr) "تعذّر حفظ المزوّد. تحقّق من الحقول ومخزن المفاتيح." else "Couldn't save the provider. Check the fields and your device keychain.",
                )
            }
            KiraButton(
                text = when {
                    saving && isAr -> "جارٍ الحفظ…"
                    saving -> "Saving…"
                    isAr -> "حفظ المزوّد"
                    else -> "Save provider"
                },
                enabled = canSave,
                busy = saving,
                modifier = Modifier.fillMaxWidth().testTag("model.save"),
                onClick = {
                    saving = true
                    failed = false
                    scope.launch {
                        val saved = onSave(ModelSetupInput(provider, endpoint.trim(), apiKey, modelId.trim(), liveModelId.trim()))
                        saving = false
                        if (saved) {
                            apiKey = ""
                            close()
                        } else {
                            failed = true
                        }
                    }
                },
            )
        }
    }
}
