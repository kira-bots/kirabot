package dev.kira.app

import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.sp

/**
 * Root composable shared by every platform shell. The placeholder follows the system light or dark
 * appearance; the design system (T-R1-UI-02) and navigation (T-R1-UI-03) replace it.
 */
@Composable
fun KiraApp() {
    val dark = isSystemInDarkTheme()
    val background = if (dark) Color(0xFF111318) else Color(0xFFF8F9FC)
    val foreground = if (dark) Color(0xFFE3E5EB) else Color(0xFF1A1C20)
    Box(
        modifier = Modifier.fillMaxSize().background(background).testTag("kira.root"),
        contentAlignment = Alignment.Center,
    ) {
        BasicText(
            text = "Kira",
            style = TextStyle(color = foreground, fontSize = 32.sp),
            modifier = Modifier.testTag("kira.placeholder"),
        )
    }
}
