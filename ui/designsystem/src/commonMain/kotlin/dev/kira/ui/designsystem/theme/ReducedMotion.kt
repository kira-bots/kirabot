package dev.kira.ui.designsystem.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf

/**
 * True when the user asked the system for less motion (AT-UI-03): continuous animations, such as the live-voice orb,
 * are then drawn still. [KiraTheme] provides the system setting; tests provide a value directly.
 */
val LocalKiraReducedMotion = staticCompositionLocalOf { false }

/**
 * The system's reduced-motion setting: Android "Remove animations" (animator duration scale 0), iOS "Reduce
 * Motion", macOS "Reduce motion". Windows and Linux report false: Kira reads no setting there yet.
 */
@Composable
expect fun systemReducesMotion(): Boolean
