package dev.kira.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import dev.kira.ui.designsystem.components.KiraButton
import dev.kira.ui.designsystem.components.KiraButtonStyle
import dev.kira.ui.designsystem.gallery.ComponentGallery
import dev.kira.ui.designsystem.theme.Kira
import dev.kira.ui.designsystem.theme.KiraSpacing
import dev.kira.ui.designsystem.theme.KiraTheme

/**
 * Root composable shared by every platform shell. Until the navigation shell lands (T-R1-UI-03) it shows the
 * launch placeholder and an entry to the component gallery (T-R1-UI-01 spike, T-R1-UI-02 debug catalog).
 */
@Composable
fun KiraApp() {
    KiraTheme {
        var gallery by rememberSaveable { mutableStateOf(false) }
        if (gallery) {
            ComponentGallery(onClose = { gallery = false })
        } else {
            Column(
                modifier = Modifier.fillMaxSize().background(Kira.colors.surface).testTag("kira.root"),
                verticalArrangement = Arrangement.spacedBy(KiraSpacing.xl, Alignment.CenterVertically),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                BasicText(
                    text = "Kira",
                    style = Kira.typography.display.copy(color = Kira.colors.onSurface),
                    modifier = Modifier.testTag("kira.placeholder"),
                )
                KiraButton(
                    "Component gallery",
                    onClick = { gallery = true },
                    style = KiraButtonStyle.Secondary,
                    modifier = Modifier.testTag("kira.open-gallery"),
                )
            }
        }
    }
}
