package dev.kira.ui.designsystem.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import platform.UIKit.UIAccessibilityIsReduceMotionEnabled

@Composable
actual fun systemReducesMotion(): Boolean = remember { UIAccessibilityIsReduceMotionEnabled() }
