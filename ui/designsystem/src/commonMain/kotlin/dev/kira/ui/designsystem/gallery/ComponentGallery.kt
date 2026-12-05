@file:OptIn(ExperimentalLayoutApi::class)

package dev.kira.ui.designsystem.gallery

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import dev.kira.ui.designsystem.components.KiraButton
import dev.kira.ui.designsystem.components.KiraButtonStyle
import dev.kira.ui.designsystem.components.KiraDatePicker
import dev.kira.ui.designsystem.components.KiraDialog
import dev.kira.ui.designsystem.components.KiraIconButton
import dev.kira.ui.designsystem.components.KiraMenu
import dev.kira.ui.designsystem.components.KiraMenuItem
import dev.kira.ui.designsystem.components.KiraProgress
import dev.kira.ui.designsystem.components.KiraSheet
import dev.kira.ui.designsystem.components.KiraSlider
import dev.kira.ui.designsystem.components.KiraSwitch
import dev.kira.ui.designsystem.components.KiraTimePicker
import dev.kira.ui.designsystem.components.KiraTopBar
import dev.kira.ui.designsystem.components.kiraWindowSemantics
import dev.kira.ui.designsystem.theme.Kira
import dev.kira.ui.designsystem.theme.KiraSpacing
import dev.kira.ui.designsystem.theme.KiraTheme

/**
 * One gallery entry: a stable [id] (test tag `gallery.<id>`), a title and the component under test. The entries
 * are public so the desktop composition benchmark and semantics tests iterate the same list the app shows
 * (T-R1-UI-01).
 */
class GalleryEntry(val id: String, val title: String, val content: @Composable () -> Unit)

/** Text that UI workflows read back to confirm an interaction took effect (tag `gallery.<id>.state`). */
@Composable
fun GalleryState(id: String, text: String) {
    BasicText(text, style = Kira.typography.caption.copy(color = Kira.colors.onSurfaceVariant), modifier = Modifier.testTag("gallery.$id.state"))
}

val galleryEntries: List<GalleryEntry> = listOf(
    GalleryEntry("button", "Buttons") {
        var taps by remember { mutableStateOf(0) }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(KiraSpacing.s), verticalArrangement = Arrangement.spacedBy(KiraSpacing.s)) {
            KiraButton("Primary", onClick = { taps++ }, modifier = Modifier.testTag("gallery.button.primary"))
            KiraButton("Secondary", onClick = { taps++ }, style = KiraButtonStyle.Secondary, modifier = Modifier.testTag("gallery.button.secondary"))
            KiraButton("Remove", onClick = { taps++ }, style = KiraButtonStyle.Destructive, modifier = Modifier.testTag("gallery.button.destructive"))
            KiraButton("Disabled", onClick = {}, enabled = false, modifier = Modifier.testTag("gallery.button.disabled"))
        }
        GalleryState("button", "Taps: $taps")
    },
    GalleryEntry("iconbutton", "Icon button") {
        var taps by remember { mutableStateOf(0) }
        KiraIconButton("Add", onClick = { taps++ }, modifier = Modifier.testTag("gallery.iconbutton.add")) {
            BasicText("+", style = Kira.typography.title.copy(color = Kira.colors.primary))
        }
        GalleryState("iconbutton", "Icon taps: $taps")
    },
    GalleryEntry("switch", "Switch") {
        var on by remember { mutableStateOf(false) }
        KiraSwitch(on, { on = it }, modifier = Modifier.testTag("gallery.switch.toggle"))
        GalleryState("switch", if (on) "Switch: on" else "Switch: off")
    },
    GalleryEntry("slider", "Slider") {
        var value by remember { mutableFloatStateOf(0.25f) }
        KiraSlider(value, { value = it }, modifier = Modifier.fillMaxWidth().testTag("gallery.slider.control"), steps = 3)
        GalleryState("slider", "Slider: ${(value * 100).toInt()}%")
    },
    GalleryEntry("progress", "Progress") {
        // Shown on request: an indeterminate indicator redraws every frame for as long as it is on screen. Left
        // running, it kept the CPU-rendered iOS simulator busy while every later gallery step was read (ui 47006210068).
        var shown by remember { mutableStateOf(false) }
        KiraButton(
            if (shown) "Hide progress" else "Show progress",
            onClick = { shown = !shown },
            style = KiraButtonStyle.Secondary,
            modifier = Modifier.testTag("gallery.progress.toggle"),
        )
        if (shown) KiraProgress(Modifier.size(32.dp).testTag("gallery.progress.indicator"))
        GalleryState("progress", if (shown) "Progress: shown" else "Progress: hidden")
    },
    GalleryEntry("dialog", "Dialog") {
        var open by remember { mutableStateOf(false) }
        var result by remember { mutableStateOf("none") }
        KiraButton("Show dialog", onClick = { open = true }, modifier = Modifier.testTag("gallery.dialog.open"))
        if (open) {
            KiraDialog(
                title = "Delete chat?",
                text = "This moves the chat to trash.",
                confirmText = "Delete",
                dismissText = "Cancel",
                destructive = true,
                onConfirm = { result = "confirmed"; open = false },
                onDismiss = { result = "dismissed"; open = false },
                modifier = Modifier.testTag("gallery.dialog.dialog"),
            )
        }
        GalleryState("dialog", "Dialog: $result")
    },
    GalleryEntry("sheet", "Bottom sheet") {
        var open by remember { mutableStateOf(false) }
        KiraButton("Show sheet", onClick = { open = true }, modifier = Modifier.testTag("gallery.sheet.open"))
        if (open) {
            KiraSheet(onDismiss = { open = false }, modifier = Modifier.testTag("gallery.sheet.sheet")) { close ->
                Column(Modifier.kiraWindowSemantics().padding(KiraSpacing.l), verticalArrangement = Arrangement.spacedBy(KiraSpacing.s)) {
                    BasicText("Approve this action?", style = Kira.typography.title.copy(color = Kira.colors.onSurface))
                    KiraButton("Close", onClick = close, modifier = Modifier.testTag("gallery.sheet.close"))
                }
            }
        }
        GalleryState("sheet", if (open) "Sheet: open" else "Sheet: closed")
    },
    GalleryEntry("menu", "Menu") {
        var open by remember { mutableStateOf(false) }
        var picked by remember { mutableStateOf("none") }
        Box {
            KiraButton("Show menu", onClick = { open = true }, modifier = Modifier.testTag("gallery.menu.open"))
            KiraMenu(
                expanded = open,
                onDismiss = { open = false },
                items = listOf(
                    KiraMenuItem("Copy") { picked = "copy" },
                    KiraMenuItem("Rename") { picked = "rename" },
                    KiraMenuItem("Delete", destructive = true) { picked = "delete" },
                ),
            )
        }
        GalleryState("menu", "Menu: $picked")
    },
    GalleryEntry("datepicker", "Date picker") {
        var day by remember { mutableStateOf<Long?>(null) }
        KiraDatePicker(initialDateMillis = 1_800_000_000_000L - 1_800_000_000_000L % 86_400_000L, onSelected = { day = it }, modifier = Modifier.testTag("gallery.datepicker.picker"))
        GalleryState("datepicker", "Date: ${day?.div(86_400_000L) ?: "none"}")
    },
    GalleryEntry("timepicker", "Time picker") {
        var time by remember { mutableStateOf("09:30") }
        KiraTimePicker(9, 30, is24Hour = true, onSelected = { h, m -> time = "${h.toString().padStart(2, '0')}:${m.toString().padStart(2, '0')}" }, modifier = Modifier.testTag("gallery.timepicker.picker"))
        GalleryState("timepicker", "Time: $time")
    },
    GalleryEntry("topbar", "Top bar") {
        // On iOS the bar is a native UINavigationBar attached to the hosting view controller, so it is shown only
        // on request: it would otherwise sit over the gallery's own controls.
        var shown by remember { mutableStateOf(false) }
        KiraSwitch(shown, { shown = it }, modifier = Modifier.testTag("gallery.topbar.toggle"))
        if (shown) KiraTopBar("Chats", modifier = Modifier.testTag("gallery.topbar.bar"))
        GalleryState("topbar", if (shown) "Top bar: shown" else "Top bar: hidden")
    },
)

/**
 * The NativeCmpKit spike gallery and debug component catalog (T-R1-UI-01, T-R1-UI-02 DoD). The switches at the
 * top flip the layout direction (Arabic RTL) and the theme without restarting the app.
 */
@Composable
fun ComponentGallery(onClose: () -> Unit, modifier: Modifier = Modifier) {
    var rtl by rememberSaveable { mutableStateOf(false) }
    var dark by rememberSaveable { mutableStateOf<Boolean?>(null) }
    val systemDark = Kira.colors.isDark
    KiraTheme(dark = dark ?: systemDark) {
        CompositionLocalProvider(LocalLayoutDirection provides if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr) {
            // The close, RTL and dark controls stay pinned above the scrolling list. In the list they were clipped at
            // the top edge after the list moved, and UI runs missed or could not find them (ui 46936044279, 47016068713).
            Column(
                modifier
                    .fillMaxSize()
                    .background(Kira.colors.surface)
                    .safeDrawingPadding(),
            ) {
                Column(
                    Modifier.zIndex(1f).fillMaxWidth()
                        .padding(start = KiraSpacing.l, end = KiraSpacing.l, top = KiraSpacing.m, bottom = KiraSpacing.s),
                    verticalArrangement = Arrangement.spacedBy(KiraSpacing.s),
                ) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(KiraSpacing.s),
                        verticalArrangement = Arrangement.spacedBy(KiraSpacing.s),
                        itemVerticalAlignment = Alignment.CenterVertically,
                    ) {
                        KiraButton("Close gallery", onClick = onClose, style = KiraButtonStyle.Secondary, modifier = Modifier.testTag("gallery.close"))
                        BasicText(if (rtl) "عربي" else "RTL", style = Kira.typography.label.copy(color = Kira.colors.onSurface))
                        KiraSwitch(rtl, { rtl = it }, modifier = Modifier.testTag("gallery.rtl"))
                        BasicText("Dark", style = Kira.typography.label.copy(color = Kira.colors.onSurface))
                        KiraSwitch(dark ?: systemDark, { dark = it }, modifier = Modifier.testTag("gallery.dark"))
                    }
                    GalleryState("layout", if (rtl) "Layout: rtl" else "Layout: ltr")
                    // AXe trees on iOS carry no switch state, so the theme is stated in text a flow can assert (ui 46884532646).
                    GalleryState("theme", if (dark ?: systemDark) "Theme: dark" else "Theme: light")
                }
                Column(
                    Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .testTag("gallery.root")
                        .clipToBounds()
                        .verticalScroll(rememberScrollState())
                        .padding(start = KiraSpacing.l, end = KiraSpacing.l, top = KiraSpacing.s, bottom = 80.dp),
                    verticalArrangement = Arrangement.spacedBy(KiraSpacing.m),
                ) {
                    galleryEntries.forEach { entry ->
                        Column(Modifier.fillMaxWidth().testTag("gallery.${entry.id}"), verticalArrangement = Arrangement.spacedBy(KiraSpacing.s)) {
                            BasicText(entry.title, style = Kira.typography.title.copy(color = Kira.colors.onSurface))
                            entry.content()
                        }
                    }
                }
            }
        }
    }
}
