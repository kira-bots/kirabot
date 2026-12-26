package dev.kira.ui.settings

import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import dev.kira.ui.designsystem.components.KiraCard
import dev.kira.ui.designsystem.components.KiraDivider
import dev.kira.ui.designsystem.components.KiraIconKind
import dev.kira.ui.designsystem.i18n.LocalKiraStrings
import dev.kira.ui.designsystem.resources.Res
import dev.kira.ui.designsystem.resources.daemon_setup_subtitle
import dev.kira.ui.designsystem.resources.daemon_setup_title
import dev.kira.ui.designsystem.resources.manage_connected_tool_servers_and_approval
import dev.kira.ui.designsystem.resources.settings_group_servers_subtitle
import dev.kira.ui.kit.theme.Kira
import org.jetbrains.compose.resources.stringResource

internal fun LazyListScope.serversSettingsSection(
    onOpenMcp: () -> Unit,
    onOpenDaemonSetup: (() -> Unit)?,
    onOpenMachines: (() -> Unit)?,
) {
    item(key = "servers-card") {
        val colors = Kira.colors
        val strings = LocalKiraStrings.current
        KiraCard(containerColor = colors.surfaceVariant) {
            SettingsGroupRow(
                title = strings.mcpTitle,
                subtitle = stringResource(Res.string.manage_connected_tool_servers_and_approval),
                icon = KiraIconKind.MCP,
                badgeTint = colors.success,
                onClick = onOpenMcp,
                modifier = Modifier.testTag("settings.mcp"),
            )
            onOpenDaemonSetup?.let { openDaemon ->
                KiraDivider()
                SettingsGroupRow(
                    title = stringResource(Res.string.daemon_setup_title),
                    subtitle = stringResource(Res.string.daemon_setup_subtitle),
                    icon = KiraIconKind.PLUS,
                    badgeTint = colors.primary,
                    onClick = openDaemon,
                    modifier = Modifier.testTag("settings.daemon"),
                )
            }
            onOpenMachines?.let { openMachines ->
                KiraDivider()
                SettingsGroupRow(
                    title = strings.machinesTitle,
                    subtitle = stringResource(Res.string.settings_group_servers_subtitle),
                    icon = KiraIconKind.MACHINES,
                    badgeTint = colors.accent,
                    onClick = openMachines,
                    modifier = Modifier.testTag("settings.machines"),
                )
            }
        }
    }
}
