@file:OptIn(ExperimentalLayoutApi::class)

package dev.kira.ui.designsystem.gallery

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import dev.kira.ui.designsystem.components.KiraButton
import dev.kira.ui.designsystem.components.KiraButtonStyle
import dev.kira.ui.designsystem.components.KiraLayers
import dev.kira.ui.designsystem.components.KiraCard
import dev.kira.ui.designsystem.components.KiraChip
import dev.kira.ui.designsystem.components.KiraDatePicker
import dev.kira.ui.designsystem.components.KiraDialog
import dev.kira.ui.designsystem.components.KiraDivider
import dev.kira.ui.designsystem.components.KiraEmptyState
import dev.kira.ui.designsystem.components.KiraIconButton
import dev.kira.ui.designsystem.components.KiraIconKind
import dev.kira.ui.designsystem.components.KiraListRow
import dev.kira.ui.designsystem.components.KiraMenu
import dev.kira.ui.designsystem.components.KiraMenuItem
import dev.kira.ui.designsystem.components.KiraMessageBubble
import dev.kira.ui.designsystem.components.KiraPillTone
import dev.kira.ui.designsystem.components.KiraProgress
import dev.kira.ui.designsystem.components.KiraActiveRoutinePill
import dev.kira.ui.designsystem.components.RoutineMessageGap
import dev.kira.ui.designsystem.components.kiraClickable
import dev.kira.ui.designsystem.components.KiraApprovalCard
import dev.kira.ui.designsystem.components.KiraSegmentedControl
import dev.kira.ui.designsystem.components.KiraSheet
import dev.kira.ui.designsystem.components.KiraSlider
import dev.kira.ui.designsystem.components.KiraStatusPill
import dev.kira.ui.designsystem.components.KiraSwitch
import dev.kira.ui.designsystem.components.KiraTextField
import dev.kira.ui.designsystem.components.KiraTimePicker
import dev.kira.ui.designsystem.components.KiraTopBar
import dev.kira.ui.designsystem.components.WorkLogToolItem
import dev.kira.ui.designsystem.components.KiraRunningPill
import dev.kira.ui.designsystem.components.RichChatCard
import dev.kira.ui.designsystem.components.parseRichChatUi
import dev.kira.ui.designsystem.resources.rich_gallery
import dev.kira.ui.designsystem.resources.rich_close_gallery
import dev.kira.ui.designsystem.resources.rich_dark
import dev.kira.ui.designsystem.resources.rich_layout_state
import dev.kira.ui.designsystem.resources.rich_theme_dark
import dev.kira.ui.designsystem.resources.rich_theme_light
import dev.kira.ui.designsystem.resources.Res
import dev.kira.ui.designsystem.resources.gallery_tab_all
import dev.kira.ui.designsystem.resources.gallery_tab_browser
import dev.kira.ui.designsystem.resources.approval_required
import dev.kira.ui.designsystem.resources.settings_thinking_effort
import dev.kira.ui.designsystem.resources.thinking_minimal
import dev.kira.ui.designsystem.resources.thinking_low
import dev.kira.ui.designsystem.resources.thinking_medium
import dev.kira.ui.designsystem.resources.thinking_high
import dev.kira.ui.designsystem.resources.gallery_tab_chat
import dev.kira.ui.designsystem.resources.gallery_tab_memory
import dev.kira.ui.designsystem.resources.gallery_tab_primitives
import dev.kira.ui.designsystem.resources.gallery_tab_schedules
import dev.kira.ui.designsystem.resources.gallery_tab_workspaces
import dev.kira.ui.kit.components.kiraWindowSemantics
import dev.kira.ui.kit.theme.Kira
import dev.kira.ui.kit.theme.KiraRadius
import dev.kira.ui.kit.theme.KiraSpacing
import dev.kira.ui.kit.theme.KiraTheme
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

enum class GalleryCategory(val id: String, val labelRes: StringResource) {
    ALL("all", Res.string.gallery_tab_all),
    PRIMITIVES("primitives", Res.string.gallery_tab_primitives),
    CHAT("chat", Res.string.gallery_tab_chat),
    SCHEDULES("schedules", Res.string.gallery_tab_schedules),
    RICH_UI("rich-ui", Res.string.rich_gallery),
    BROWSER("browser", Res.string.gallery_tab_browser),
    MEMORY("memory", Res.string.gallery_tab_memory),
    WORKSPACES("workspaces", Res.string.gallery_tab_workspaces),
    APPROVAL("approval", Res.string.approval_required),
}

/**
 * One gallery entry: a stable [id] (test tag `gallery.<id>`), a [category], a title and the component under test.
 * The entries are public so the desktop composition benchmark and semantics tests iterate the same list the app shows
 * (T-R1-UI-01).
 */
@Immutable
class GalleryEntry(
    val id: String,
    val title: String,
    val category: GalleryCategory = GalleryCategory.PRIMITIVES,
    val content: @Composable () -> Unit,
)

/** Text that UI workflows read back to confirm an interaction took effect (tag `gallery.<id>.state`). */
@Composable
fun GalleryState(id: String, text: String, modifier: Modifier = Modifier) {
    BasicText(text, style = Kira.typography.caption.copy(color = Kira.colors.onSurfaceVariant), modifier = modifier.testTag("gallery.$id.state"))
}

val galleryEntries: List<GalleryEntry> = listOf(
    // --- 1. Primitives & Controls (preserves original 11 spike IDs & order for UI tests) ---
    GalleryEntry("button", "Buttons", GalleryCategory.PRIMITIVES) {
        var taps by remember { mutableIntStateOf(0) }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(KiraSpacing.s), verticalArrangement = Arrangement.spacedBy(KiraSpacing.s)) {
            KiraButton("Primary", onClick = { taps++ }, modifier = Modifier.testTag("gallery.button.primary"))
            KiraButton("Secondary", onClick = { taps++ }, style = KiraButtonStyle.Secondary, modifier = Modifier.testTag("gallery.button.secondary"))
            KiraButton("Remove", onClick = { taps++ }, style = KiraButtonStyle.Destructive, modifier = Modifier.testTag("gallery.button.destructive"))
            KiraButton("Disabled", onClick = {}, enabled = false, modifier = Modifier.testTag("gallery.button.disabled"))
        }
        GalleryState("button", "Taps: $taps")
    },
    GalleryEntry("iconbutton", "Icon button", GalleryCategory.PRIMITIVES) {
        var taps by remember { mutableIntStateOf(0) }
        KiraIconButton("Add", onClick = { taps++ }, modifier = Modifier.testTag("gallery.iconbutton.add")) {
            BasicText("+", style = Kira.typography.title.copy(color = Kira.colors.primary))
        }
        GalleryState("iconbutton", "Icon taps: $taps")
    },
    GalleryEntry("switch", "Switch", GalleryCategory.PRIMITIVES) {
        var on by remember { mutableStateOf(false) }
        KiraSwitch(on, { on = it }, modifier = Modifier.testTag("gallery.switch.toggle"))
        GalleryState("switch", if (on) "Switch: on" else "Switch: off")
    },
    GalleryEntry("slider", "Slider", GalleryCategory.PRIMITIVES) {
        var value by remember { mutableFloatStateOf(0.25f) }
        KiraSlider(value, { value = it }, modifier = Modifier.fillMaxWidth().testTag("gallery.slider.control"), steps = 3)
        GalleryState("slider", "Slider: ${(value * 100).toInt()}%")
    },
    GalleryEntry("progress", "Progress", GalleryCategory.PRIMITIVES) {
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
    GalleryEntry("dialog", "Dialog", GalleryCategory.PRIMITIVES) {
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
    GalleryEntry("sheet", "Bottom sheet & keyboard dismiss", GalleryCategory.PRIMITIVES) {
        var open by remember { mutableStateOf(false) }
        var note by remember { mutableStateOf("") }
        KiraButton("Show sheet", onClick = { open = true }, modifier = Modifier.testTag("gallery.sheet.open"))
        if (open) {
            KiraSheet(onDismiss = { open = false }, modifier = Modifier.testTag("gallery.sheet.sheet")) { close ->
                Column(Modifier.kiraWindowSemantics().padding(KiraSpacing.l), verticalArrangement = Arrangement.spacedBy(KiraSpacing.s)) {
                    BasicText("Approve this action?", style = Kira.typography.title.copy(color = Kira.colors.onSurface))
                    KiraTextField(
                        value = note,
                        onValueChange = { note = it },
                        placeholder = "Tap empty space below to dismiss keyboard…",
                        singleLine = true,
                        inputModifier = Modifier.testTag("gallery.sheet.input"),
                    )
                    Spacer(Modifier.height(16.dp).fillMaxWidth().testTag("gallery.sheet.empty-space"))
                    KiraButton("Close", onClick = close, modifier = Modifier.testTag("gallery.sheet.close"))
                }
            }
        }
        GalleryState("sheet", if (open) "Sheet: open" else "Sheet: closed")
    },
    GalleryEntry("menu", "Menu", GalleryCategory.PRIMITIVES) {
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
    GalleryEntry("datepicker", "Date picker", GalleryCategory.PRIMITIVES) {
        var day by remember { mutableStateOf<Long?>(null) }
        KiraDatePicker(initialDateMillis = 1_800_000_000_000L - 1_800_000_000_000L % 86_400_000L, onSelected = { day = it }, modifier = Modifier.testTag("gallery.datepicker.picker"))
        GalleryState("datepicker", "Date: ${day?.div(86_400_000L) ?: "none"}")
    },
    GalleryEntry("timepicker", "Time picker", GalleryCategory.PRIMITIVES) {
        var time by remember { mutableStateOf("09:30") }
        KiraTimePicker(9, 30, is24Hour = true, onSelected = { h, m -> time = "${h.toString().padStart(2, '0')}:${m.toString().padStart(2, '0')}" }, modifier = Modifier.testTag("gallery.timepicker.picker"))
        GalleryState("timepicker", "Time: $time")
    },
    GalleryEntry("topbar", "Top bar", GalleryCategory.PRIMITIVES) {
        // On iOS the bar is a native UINavigationBar attached to the hosting view controller, so it is shown only
        // on request: it would otherwise sit over the gallery's own controls.
        var shown by remember { mutableStateOf(false) }
        KiraSwitch(shown, { shown = it }, modifier = Modifier.testTag("gallery.topbar.toggle"))
        if (shown) KiraTopBar("Chats", modifier = Modifier.testTag("gallery.topbar.bar"))
        GalleryState("topbar", if (shown) "Top bar: shown" else "Top bar: hidden")
    },
    GalleryEntry("controls", "Chips, pills, segmented control & input", GalleryCategory.PRIMITIVES) {
        var seg by remember { mutableIntStateOf(0) }
        var query by remember { mutableStateOf("Kira design system") }
        KiraSegmentedControl(
            options = listOf("Overview", "Details", "Logs"),
            selectedIndex = seg,
            onSelect = { seg = it },
            modifier = Modifier.fillMaxWidth(),
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            KiraStatusPill("Accent", tone = KiraPillTone.ACCENT, showDot = true)
            KiraStatusPill("Success", tone = KiraPillTone.SUCCESS, showDot = true)
            KiraStatusPill("Warning", tone = KiraPillTone.WARNING, showDot = true)
            KiraStatusPill("Danger", tone = KiraPillTone.DANGER, showDot = true)
            KiraStatusPill("Neutral", tone = KiraPillTone.NEUTRAL)
        }
        KiraTextField(
            value = query,
            onValueChange = { query = it },
            placeholder = "Type a message…",
            singleLine = true,
        )
    },

    // --- 2. Chat & Streaming ---
    GalleryEntry("chat-bubbles", "Chat bubbles, Markdown, BiDi & Work Log", GalleryCategory.CHAT) {
        Column {
            val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
            KiraActiveRoutinePill(
                autoTitle = if (rtl) "تقرير النشر" else "Deployment report",
                intervalLabel = if (rtl) "كل ساعتين" else "Every 2 hours",
                onStopChatAutomation = {},
            )
            Spacer(Modifier.height(RoutineMessageGap))
            KiraMessageBubble(
                roleLabel = "Kira",
                text = if (rtl) "اكتمل النشر." else "Deployment complete.",
                isUser = false,
                timestampLabel = "12:48 PM",
                messageId = "gal-routine",
            )
        }
        KiraMessageBubble(
            roleLabel = "You",
            text = "Summarize today's deploy and check BTC spot price.",
            isUser = true,
            timestampLabel = "9:41 AM",
            messageId = "gal-user-1",
        )
        KiraMessageBubble(
            roleLabel = "Kira",
            text = "**Deploy v0.1.1 succeeded** across `kira-daemon` & `kira-llm-kit`.\n\n- Zero `macos-*` runners\n- OpenCode `x-opencode-session` verified\n\nمرحباً! التحديث جاهز بالكامل.",
            isUser = false,
            timestampLabel = "9:41 AM",
            messageId = "gal-ai-1",
            reasoningSummary = if (LocalLayoutDirection.current == LayoutDirection.Rtl) {
                "راجعت إصدارات المكتبات وحالة الاتصال. استجاب المضيف، لكن بعض الأدوات لم تكمل الفحص. احتفظت بنتائج الخطوات الناجحة وأدرجت العمليات التي تحتاج إلى إعادة المحاولة."
            } else {
                "I checked the four library versions and the workspace connection. The host responded, but some checks did not finish. I kept the completed results and listed the steps that need another attempt."
            },
            toolCalls = listOf(
                WorkLogToolItem("tc1", "daemon_host_status", "succeeded", 320L, false, "kira-daemon --version"),
                WorkLogToolItem("tc2", "tool_batch", "partial_failure", 480L, true, "BTC spot USD"),
                WorkLogToolItem("tc3", "tool_batch", "failed", 0L),
            ),
            citations = listOf("https://github.com/kira-bots/kirabot"),
        )
    },
    GalleryEntry("chat-hitl", "Approval", GalleryCategory.APPROVAL) {
        KiraApprovalCard(
            effectId = "gallery", kind = "Git", target = "git push origin feature",
            ceoJson = "{}", tainted = false, expired = false,
            onApprove = {}, onDeny = {}, onApproveSession = {}, onEnableFullAutonomy = {},
            workspaceLabel = "Studio",
        )
        var effort by remember { mutableIntStateOf(3) }
        Text(stringResource(Res.string.settings_thinking_effort), style = Kira.typography.label, color = Kira.colors.onSurface)
        KiraSegmentedControl(
            options = listOf(
                stringResource(Res.string.thinking_minimal), stringResource(Res.string.thinking_low),
                stringResource(Res.string.thinking_medium), stringResource(Res.string.thinking_high),
            ),
            selectedIndex = effort,
            onSelect = { effort = it },
            modifier = Modifier.fillMaxWidth(),
        )
    },

    // --- 3. Schedules & Automations ---
    GalleryEntry("schedule-cards", "Updatable schedule cards (High / Medium / Low)", GalleryCategory.SCHEDULES) {
        var lastOpened by remember { mutableStateOf("none") }
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            KiraMessageBubble(
                roleLabel = "Kira",
                text = "[[kira-schedule|daemon=oblien|daemonId=d1|scheduleId=sched_btc|title=BTC Price Alert|status=completed|priority=high|runs=14|ts=1798360000000]]\nBTC crossed $102,450 (+3.8% 24h) on Coinbase.",
                isUser = false,
                messageId = "gal-sched-high",
                onOpenScheduleHistory = { _, sid, _, _ -> lastOpened = sid },
            )
            KiraMessageBubble(
                roleLabel = "Kira",
                text = "[[kira-schedule|daemon=oblien|daemonId=d1|scheduleId=sched_x|title=X Auto Reply Monitor|status=completed|priority=medium|runs=28|ts=1798360100000]]\nReplied to @kira_tester (1 new mention).",
                isUser = false,
                messageId = "gal-sched-med",
                onOpenScheduleHistory = { _, sid, _, _ -> lastOpened = sid },
            )
            KiraMessageBubble(
                roleLabel = "Kira",
                text = "[[kira-schedule|daemon=oblien|daemonId=d1|scheduleId=sched_health|title=Nightly Health Digest|status=completed|priority=low|runs=50|ts=1798360200000]]\nAll 3 workspaces online · disk usage 41%.",
                isUser = false,
                messageId = "gal-sched-low",
                onOpenScheduleHistory = { _, sid, _, _ -> lastOpened = sid },
            )
        }
        GalleryState("schedule-cards", "Opened history: $lastOpened")
    },
    GalleryEntry("schedule-history", "Paginated execution history, priority & retention cap", GalleryCategory.SCHEDULES) {
        var priority by remember { mutableStateOf("medium") }
        var retentionCap by remember { mutableIntStateOf(50) }
        var visibleCount by remember { mutableIntStateOf(3) }
        KiraCard(modifier = Modifier.fillMaxWidth()) {
            Text("Notification priority", style = Kira.typography.caption, color = Kira.colors.onSurfaceVariant)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("high" to "High · Ringtone", "medium" to "Medium · Ping", "low" to "Low · Silent").forEach { (k, lbl) ->
                    KiraChip(label = lbl, selected = priority == k, onClick = { priority = k })
                }
            }
            Text("Retention cap (keep $retentionCap runs)", style = Kira.typography.caption, color = Kira.colors.onSurfaceVariant)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(10, 25, 50, 100, 250).forEach { cap ->
                    KiraChip(label = "$cap", selected = retentionCap == cap, onClick = { retentionCap = cap })
                }
            }
            KiraDivider()
            (1..visibleCount).forEach { idx ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    KiraStatusPill(if (idx == 2) "No-op" else "Action", tone = if (idx == 2) KiraPillTone.NEUTRAL else KiraPillTone.SUCCESS)
                    Text("Run #${29 - idx} · ${idx * 2}m ago", style = Kira.typography.caption, color = Kira.colors.onSurfaceVariant)
                }
            }
            if (visibleCount < 5) {
                KiraButton("Load older runs", style = KiraButtonStyle.Secondary, onClick = { visibleCount = 5 })
            }
        }
        GalleryState("schedule-history", "Priority: $priority · Cap: $retentionCap · Rows: $visibleCount")
    },
    GalleryEntry("schedule-automations", "Active automation pill & reusable script card", GalleryCategory.SCHEDULES) {
        KiraCard(modifier = Modifier.fillMaxWidth()) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                KiraStatusPill("Active · Every 2 min", tone = KiraPillTone.SUCCESS, showDot = true)
                KiraStatusPill("python3", tone = KiraPillTone.ACCENT)
                KiraStatusPill("oblien", tone = KiraPillTone.NEUTRAL)
            }
            Text("x_auto_reply.py — Monitors mentions & replies once per post", style = Kira.typography.body, color = Kira.colors.onSurface)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                KiraButton("Run now", onClick = {})
                KiraButton("Pause", style = KiraButtonStyle.Destructive, onClick = {})
            }
        }
    },

    // --- 4. Browser & HITL ---
    GalleryEntry("rich-ui", "Rich UI & Debug", GalleryCategory.RICH_UI) {
        RichGallery()
    },
    GalleryEntry("browser-bar", "Live browser bar (Phone / Daemon) & Passkey notice", GalleryCategory.BROWSER) {
        KiraCard(modifier = Modifier.fillMaxWidth()) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                KiraStatusPill("Daemon · oblien", tone = KiraPillTone.ACCENT, showDot = true)
                KiraStatusPill("Human Control · AI Blind", tone = KiraPillTone.WARNING, showDot = true)
            }
            Text("https://x.com/home", style = Kira.typography.caption, color = Kira.colors.onSurfaceVariant)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                KiraButton("Take Control", onClick = {})
                KiraButton("Sync Cookies", style = KiraButtonStyle.Secondary, onClick = {})
            }
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(KiraRadius.m))
                .background(Kira.colors.surfaceElevated)
                .border(1.dp, Kira.colors.primary.copy(alpha = 0.35f), RoundedCornerShape(KiraRadius.m))
                .padding(12.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Passkey detected on remote browser", style = Kira.typography.label.copy(fontWeight = FontWeight.SemiBold), color = Kira.colors.onSurface)
                Text("Continue on your iPhone to use Face ID / iCloud Keychain.", style = Kira.typography.caption, color = Kira.colors.onSurfaceVariant)
            }
        }
    },

    // --- 5. Memory, Reminders & Spaces ---
    GalleryEntry("memory-reminders", "Memory, reminders, spaces & empty state", GalleryCategory.MEMORY) {
        var selectedSpace by remember { mutableStateOf("Personal") }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("Personal", "Work", "Research").forEach { sp ->
                KiraChip(label = sp, selected = selectedSpace == sp, onClick = { selectedSpace = sp })
            }
        }
        KiraCard(modifier = Modifier.fillMaxWidth()) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                KiraStatusPill("Preference", tone = KiraPillTone.ACCENT)
                KiraStatusPill("High confidence", tone = KiraPillTone.SUCCESS)
            }
            Text("Prefers concise Arabic replies with technical terms kept in English.", style = Kira.typography.body, color = Kira.colors.onSurface)
            KiraDivider()
            KiraListRow(
                title = "Pay cloud invoice",
                subtitle = "Tomorrow · 09:00 AM · Ringtone",
                leadingIcon = KiraIconKind.CLOCK,
                trailingText = "Snooze 15m",
            )
        }
        KiraEmptyState(
            title = "No pending reminders",
            subtitle = "Ask Kira to remind you about anything.",
            icon = KiraIconKind.CHECK,
        )
    },

    // --- 6. Workspaces, MCP & Settings ---
    GalleryEntry("workspaces-settings", "Paired daemon, MCP server & settings rows", GalleryCategory.WORKSPACES) {
        var remoteOffload by remember { mutableStateOf(true) }
        KiraCard(modifier = Modifier.fillMaxWidth()) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                KiraStatusPill("Online · oblien", tone = KiraPillTone.SUCCESS, showDot = true)
                KiraStatusPill("v0.2.3", tone = KiraPillTone.ACCENT)
                KiraStatusPill("browser.cdp", tone = KiraPillTone.NEUTRAL)
                KiraStatusPill("schedules.priority", tone = KiraPillTone.NEUTRAL)
            }
            KiraListRow(
                title = "MCP · github-server",
                subtitle = "18 tools ready · stdio transport",
                leadingIcon = KiraIconKind.TERMINAL,
                trailingText = "Connected",
            )
            KiraDivider()
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Offload long turns to Workspace", style = Kira.typography.label, color = Kira.colors.onSurface)
                    Text("Monthly budget: $4.20 / $25.00", style = Kira.typography.caption, color = Kira.colors.onSurfaceVariant)
                }
                KiraSwitch(remoteOffload, { remoteOffload = it })
            }
        }
    },
)

/**
 * The NativeCmpKit spike gallery and complete Kira component catalog (T-R1-UI-01, T-R1-UI-02 DoD).
 * Includes pinned RTL/Dark switches and wrapped category filter chips covering Primitives,
 * Chat & Streaming, Schedules & Automations, Browser & HITL, Memory/Reminders/Spaces, and Workspaces/Settings.
 */
@Composable
fun ComponentGallery(onClose: () -> Unit, modifier: Modifier = Modifier) {
    val systemRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    var rtlOverride by rememberSaveable { mutableStateOf<Boolean?>(null) }
    val rtl = rtlOverride ?: systemRtl
    var dark by rememberSaveable { mutableStateOf<Boolean?>(null) }
    var activeCategory by rememberSaveable { mutableStateOf(GalleryCategory.ALL) }
    val systemDark = Kira.colors.isDark
    val visibleEntries = remember(activeCategory) {
        if (activeCategory == GalleryCategory.ALL) galleryEntries
        else galleryEntries.filter { it.category == activeCategory }
    }
    KiraTheme(dark = dark ?: systemDark) {
        CompositionLocalProvider(LocalLayoutDirection provides if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr) {
            // The close, RTL, dark and category filter controls stay pinned above the scrolling list.
            Column(
                modifier
                    .fillMaxSize()
                    .background(KiraLayers.canvas)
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
                        KiraButton(stringResource(Res.string.rich_close_gallery), onClick = onClose, style = KiraButtonStyle.Secondary, modifier = Modifier.testTag("gallery.close"))
                        BasicText(if (rtl) "عربي" else "RTL", style = Kira.typography.label.copy(color = Kira.colors.onSurface))
                        KiraSwitch(rtl, { rtlOverride = it }, modifier = Modifier.testTag("gallery.rtl"))
                        BasicText(
                            stringResource(Res.string.rich_dark),
                            modifier = Modifier.testTag("gallery.dark.label").kiraClickable { dark = !(dark ?: systemDark) },
                            style = Kira.typography.label.copy(color = Kira.colors.onSurface),
                        )
                        KiraSwitch(dark ?: systemDark, { dark = it }, modifier = Modifier.testTag("gallery.dark"))
                    }
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        GalleryCategory.entries.forEach { cat ->
                            KiraChip(
                                label = stringResource(cat.labelRes),
                                selected = activeCategory == cat,
                                onClick = { activeCategory = cat },
                                modifier = Modifier.testTag("gallery.tab.${cat.id}"),
                            )
                        }
                    }
                    GalleryState("layout", stringResource(Res.string.rich_layout_state, if (rtl) "rtl" else "ltr"))
                    // AXe trees on iOS carry no switch state, so the theme is stated in text a flow can assert (ui 46884532646).
                    GalleryState("theme", stringResource(if (dark ?: systemDark) Res.string.rich_theme_dark else Res.string.rich_theme_light))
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
                    visibleEntries.forEach { entry ->
                        key(entry.id) {
                            Column(Modifier.fillMaxWidth().testTag("gallery.${entry.id}"), verticalArrangement = Arrangement.spacedBy(KiraSpacing.s)) {
                                BasicText(if (entry.category == GalleryCategory.RICH_UI || entry.category == GalleryCategory.APPROVAL) stringResource(entry.category.labelRes) else entry.title, style = Kira.typography.title.copy(color = Kira.colors.onSurface))
                                entry.content()
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RichGallery() {
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    fun t(en: String, ar: String) = if (rtl) ar else en
    val sample = remember(rtl) {
        val fields = """[{"label":"${t("Android", "أندرويد")}","value":"98%","delta":"+4%","trend":"positive"},{"label":"iOS","value":"94%","delta":"−1%","trend":"negative"}]"""
        val steps = """[{"label":"${t("Build", "البناء")}","status":"completed","detail":"8483f105"},{"label":"${t("Test", "الاختبار")}","status":"active"}]"""
        val title = t("Release checks", "فحوص الإصدار")
        val summary = t("Two checks remain", "تبقّى فحصان")
        val label = t("Copy", "نسخ")
        val examples = listOf(
            """{"type":"metrics","title":"$title","items":$fields}""",
            """{"type":"bars","items":[{"label":"CPU","value":32},{"label":"RAM","value":68}]}""",
            """{"type":"sparkline","title":"${t("Throughput", "معدل المعالجة")}","values":[2,7,4,6,5,9,14,11,18]}""",
            """{"type":"summary","body":"$summary"}""",
            """{"type":"key_value","items":[{"label":"SHA","value":"8483f105"}]}""",
            """{"type":"comparison","items":$fields}""",
            """{"type":"checklist","items":$steps}""",
            """{"type":"timeline","items":$steps}""",
            """{"type":"tabs","items":[{"label":"${t("Summary", "ملخص")}","body":"$summary"},{"label":"${t("Details", "التفاصيل")}","body":"Android · iOS"}]}""",
            """{"type":"callout","tone":"warning","body":"$summary"}""",
            """{"type":"diff","code":"- retries = 1\n+ retries = 3"}""",
            """{"type":"actions","items":[{"actionType":"copy","payload":"$summary","label":"$label"}]}""",
        )
        val report = """{"title":"${t("Bug report", "تقرير خطأ")}","severity":"${t("High", "مرتفعة")}","buildSha":"8483f105","daemonVersion":"1.8","buildId":"42","rootCause":"${t("The worker timed out.", "انتهت مهلة العامل.")}","evidence":"RPC timeout","logSlice":"12:42 worker timeout"}"""
        parseRichChatUi(examples.joinToString("") { "[[kira-ui]]$it[[/kira-ui]]" } +
            "[[kira-bug-report]]$report[[/kira-bug-report]]", false)
    }
    KiraRunningPill(t("Workspace", "مساحة العمل"))
    sample.forEachIndexed { index, part ->
        Column(Modifier.fillMaxWidth().testTag(if (index == sample.lastIndex) "gallery.rich.report" else "gallery.rich.$index")) {
            RichChatCard(part, true, null, null)
        }
    }
}
