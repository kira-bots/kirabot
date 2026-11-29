package dev.kira.ui.designsystem.components

import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId

actual fun Modifier.kiraWindowSemantics(): Modifier = semantics {
    testTagsAsResourceId = true
}
