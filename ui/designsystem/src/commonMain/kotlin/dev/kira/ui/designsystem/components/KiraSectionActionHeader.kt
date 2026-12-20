package dev.kira.ui.designsystem.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import dev.kira.ui.designsystem.theme.KiraSpacing
import kotlin.math.roundToInt

/** Keep both the section introduction and its action readable on compact or large-type screens. */
@Composable
fun KiraSectionActionHeader(title: String, subtitle: String, action: @Composable () -> Unit) {
    val fontScale = LocalDensity.current.fontScale
    Layout(
        modifier = Modifier.fillMaxWidth(),
        content = {
            KiraSectionHeader(title, subtitle = subtitle)
            Box { action() }
        },
    ) { measurables, constraints ->
        val horizontalSpacingPx = KiraSpacing.m.roundToPx()
        val verticalSpacingPx = KiraSpacing.s.roundToPx()
        val actionPlaceable = measurables[1].measure(constraints.copy(minWidth = 0, minHeight = 0))

        val hasAction = actionPlaceable.width > 0 || actionPlaceable.height > 0
        if (!hasAction) {
            val headerPlaceable = measurables[0].measure(constraints.copy(minHeight = 0))
            val width = if (constraints.hasBoundedWidth) constraints.maxWidth else headerPlaceable.width
            val height = headerPlaceable.height.coerceIn(constraints.minHeight, constraints.maxHeight)
            return@Layout layout(width, height) {
                headerPlaceable.placeRelative(0, 0)
            }
        }

        if (!constraints.hasBoundedWidth) {
            val headerPlaceable = measurables[0].measure(constraints.copy(minWidth = 0, minHeight = 0))
            val width = headerPlaceable.width + horizontalSpacingPx + actionPlaceable.width
            val height = maxOf(headerPlaceable.height, actionPlaceable.height)
                .coerceIn(constraints.minHeight, constraints.maxHeight)
            return@Layout layout(width, height) {
                headerPlaceable.placeRelative(0, (height - headerPlaceable.height) / 2)
                actionPlaceable.placeRelative(
                    headerPlaceable.width + horizontalSpacingPx,
                    (height - actionPlaceable.height) / 2,
                )
            }
        }

        val maxWidth = constraints.maxWidth
        val minTitleWidthPx = maxOf((180.dp * fontScale).roundToPx(), (maxWidth * 0.45f).roundToInt())
        val availableTitleWidth = maxWidth - actionPlaceable.width - horizontalSpacingPx

        if (availableTitleWidth >= minTitleWidthPx) {
            val headerPlaceable = measurables[0].measure(
                constraints.copy(
                    minWidth = availableTitleWidth,
                    maxWidth = availableTitleWidth,
                    minHeight = 0,
                ),
            )
            val height = maxOf(headerPlaceable.height, actionPlaceable.height)
                .coerceIn(constraints.minHeight, constraints.maxHeight)
            layout(maxWidth, height) {
                headerPlaceable.placeRelative(0, (height - headerPlaceable.height) / 2)
                actionPlaceable.placeRelative(
                    maxWidth - actionPlaceable.width,
                    (height - actionPlaceable.height) / 2,
                )
            }
        } else {
            val headerPlaceable = measurables[0].measure(
                constraints.copy(
                    minWidth = maxWidth,
                    maxWidth = maxWidth,
                    minHeight = 0,
                ),
            )
            val height = (headerPlaceable.height + verticalSpacingPx + actionPlaceable.height)
                .coerceIn(constraints.minHeight, constraints.maxHeight)
            layout(maxWidth, height) {
                headerPlaceable.placeRelative(0, 0)
                actionPlaceable.placeRelative(0, headerPlaceable.height + verticalSpacingPx)
            }
        }
    }
}
