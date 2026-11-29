package dev.kira.ui.designsystem.components

import androidx.compose.ui.Modifier

/**
 * Propagates `testTag` values as Android `resource_id` inside separate popup/dialog/sheet windows
 * (which do not inherit the root Activity's `testTagsAsResourceId = true` modifier).
 */
expect fun Modifier.kiraWindowSemantics(): Modifier
