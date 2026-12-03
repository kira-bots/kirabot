@file:OptIn(ExperimentalKiraUiApi::class, ExperimentalMaterial3Api::class)

package dev.kira.ui.designsystem.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.kira.ui.designsystem.theme.Kira
import io.github.apdelrahman1911.kira.ui.ExperimentalKiraUiApi
import io.github.apdelrahman1911.kira.ui.navigation.AdaptiveNavigationBar
import io.github.apdelrahman1911.kira.ui.navigation.AdaptiveScaffold
import io.github.apdelrahman1911.kira.ui.navigation.AdaptiveTopBar
import io.github.apdelrahman1911.kira.ui.navigation.UIKitNavigationBarConfiguration
import io.github.apdelrahman1911.kira.ui.navigation.UIKitTabBarConfiguration
import io.github.apdelrahman1911.kira.ui.navigation.UIKitUIBarButtonItem
import io.github.apdelrahman1911.kira.ui.navigation.UIKitUITabBarItem
import io.github.apdelrahman1911.kira.ui.uikit.UIKitImage

internal expect val nativeBarsAreUIKit: Boolean

@Composable
internal expect fun SizeNativeBarActions(leading: List<UIKitUIBarButtonItem>, trailing: List<UIKitUIBarButtonItem>)

/** AdaptiveScaffold owns system and native-bar insets. Consume its measured padding exactly once. */
@Composable
fun KiraMobileScaffold(
    title: String,
    backLabel: String,
    searchLabel: String,
    moreLabel: String,
    showTopBar: Boolean,
    onBack: (() -> Unit)?,
    onSearch: (() -> Unit)?,
    menu: List<KiraMenuItem>,
    destinations: List<KiraNavDestination>,
    compactTabLabels: Boolean,
    content: @Composable (Modifier) -> Unit,
) {
    val colors = Kira.colors
    val selectedTab = destinations.firstOrNull { it.selected }?.testTag
    val barState = key(title, selectedTab, showTopBar) { rememberTopAppBarState() }
    val scrollBehavior = TopAppBarDefaults.enterAlwaysScrollBehavior(state = barState)
    var menuOpen by remember(title, showTopBar) { mutableStateOf(false) }
    val collapse = showTopBar && onBack == null
    val materialCollapsed by remember(barState, collapse) {
        derivedStateOf { collapse && !nativeBarsAreUIKit && barState.collapsedFraction >= 0.99f }
    }
    var hiddenOnScroll by remember(selectedTab, showTopBar) { mutableStateOf(false) }
    val threshold = with(LocalDensity.current) { 48.dp.toPx() }
    // UIKit pins its bar to the host view and ignores Material scrollBehavior. Its observer
    // never consumes the list's gesture; the native bar and its measured inset retire together.
    val nativeScroll = remember(selectedTab, showTopBar, threshold) {
        object : NestedScrollConnection {
            var travel = 0f
            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput) {
                    val dy = if (hiddenOnScroll && available.y > 0) available.y else consumed.y
                    if (dy != 0f) {
                        if (dy * travel < 0f) travel = 0f
                        travel = (travel + dy).coerceIn(-threshold, threshold)
                        if (travel <= -threshold) hiddenOnScroll = true
                        if (travel >= threshold / 3f) hiddenOnScroll = false
                    }
                }
                return Offset.Zero
            }
        }
    }
    AdaptiveScaffold(
        modifier = Modifier.fillMaxSize().then(
            when {
                !collapse -> Modifier
                nativeBarsAreUIKit -> Modifier.nestedScroll(nativeScroll)
                else -> Modifier.nestedScroll(scrollBehavior.nestedScrollConnection)
            },
        ),
        containerColor = colors.surface,
        contentColor = colors.onSurface,
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            if (showTopBar && !(nativeBarsAreUIKit && collapse && hiddenOnScroll)) {
                val (leadingItems, trailingItems) = rememberNativeBarItems(backLabel, onBack, searchLabel, onSearch, moreLabel, menu)
                AdaptiveTopBar(
                    title = {
                        if (!materialCollapsed) {
                            Text(
                                title,
                                style = Kira.typography.title,
                                modifier = Modifier.fillMaxWidth().testTag("kira.placeholder"),
                            )
                        }
                    },
                    navigationIcon = {
                        if (onBack != null) {
                            KiraCircleIconButton(KiraIconKind.BACK, backLabel, onBack, modifier = Modifier.testTag("shell.back"))
                        }
                    },
                    actions = {
                        if (!materialCollapsed && onSearch != null) {
                            KiraCircleIconButton(KiraIconKind.SEARCH, searchLabel, onSearch, modifier = Modifier.testTag("nav.search"))
                        }
                        if (!materialCollapsed) Box {
                            KiraCircleIconButton(
                                KiraIconKind.MORE, moreLabel, { menuOpen = true },
                                modifier = Modifier.testTag("shell.more"),
                            )
                            KiraMenu(menuOpen, onDismiss = { menuOpen = false }, items = menu)
                        }
                    },
                    expandedHeight = with(LocalDensity.current) { maxOf(48.dp, Kira.typography.title.lineHeight.toDp() + 12.dp) },
                    scrollBehavior = scrollBehavior.takeIf { collapse },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = colors.surface,
                        scrolledContainerColor = colors.surface,
                        titleContentColor = colors.onSurface,
                    ),
                    iosTitle = title,
                    iosLeadingItems = leadingItems,
                    iosTrailingItems = trailingItems,
                    iosConfiguration = UIKitNavigationBarConfiguration(titleColor = colors.onSurface, tintColor = colors.primary).also {
                        TopBarDiagnostics.record(title, leadingItems, trailingItems, it)
                    },
                )
                if (nativeBarsAreUIKit) SizeNativeBarActions(leadingItems, trailingItems)
            }
        },
        bottomBar = {
            if (destinations.isNotEmpty()) MobileTabs(destinations, compactTabLabels)
        },
    ) { inner: PaddingValues ->
        content(Modifier.fillMaxSize().padding(inner).consumeWindowInsets(inner))
    }
}

@Composable
private fun MobileTabs(destinations: List<KiraNavDestination>, compactLabels: Boolean) {
    val colors = Kira.colors
    val nativeItems = destinations.map { tab ->
        val symbol = when (tab.icon) {
            KiraIconKind.CHAT -> "bubble.left.and.bubble.right"
            KiraIconKind.MEMORY -> if (tab.badgeDot) "bookmark.circle" else "bookmark"
            KiraIconKind.MACHINES -> "terminal"
            KiraIconKind.INBOX -> if (tab.badgeDot) "tray.full" else "tray"
            else -> "circle"
        }
        UIKitUITabBarItem(tab.label, UIKitImage.SystemName(symbol), UIKitImage.SystemName("$symbol.fill"))
    }
    val compactBand = if (!nativeBarsAreUIKit && LocalDensity.current.fontScale <= 1.15f) {
        Modifier.heightIn(max = 62.dp + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding())
    } else Modifier
    AdaptiveNavigationBar(
        modifier = Modifier.testTag("nav.floating-bar").then(compactBand),
        containerColor = colors.surface,
        contentColor = colors.onSurfaceVariant,
        tonalElevation = 0.dp,
        iosItems = nativeItems,
        iosSelectedIndex = destinations.indexOfFirst { it.selected },
        iosOnItemSelected = { destinations.getOrNull(it)?.onClick?.invoke() },
        iosConfiguration = UIKitTabBarConfiguration(selectedItemColor = colors.primary, unselectedItemColor = colors.onSurfaceVariant),
    ) {
        destinations.forEach { tab ->
            val tint = if (tab.selected) colors.primary else colors.onSurfaceVariant
            Column(
                modifier = Modifier.weight(if (compactLabels && tab.selected) 1.7f else 1f).testTag(tab.testTag)
                    .kiraActionSemantics(tab.label, Role.Tab, selectedState = tab.selected, onClick = tab.onClick)
                    .kiraClickable(
                        shape = RoundedCornerShape(12.dp),
                        role = Role.Tab, onClick = tab.onClick,
                    )
                    .heightIn(min = 48.dp)
                    .padding(horizontal = 2.dp, vertical = 3.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Box(contentAlignment = Alignment.TopEnd) {
                    KiraVectorIcon(tab.icon, tint, size = 20.dp)
                    if (tab.badgeDot && !tab.selected) {
                        Box(Modifier.size(5.dp).clip(CircleShape).background(colors.primary))
                    }
                }
                if (!compactLabels || tab.selected) {
                    Text(
                        tab.label, style = Kira.typography.caption, color = tint, textAlign = TextAlign.Center,
                        modifier = Modifier.clearAndSetSemantics {},
                    )
                }
            }
        }
    }
}

/**
 * NativeCmpKit rebuilds the UIKit bar items whenever the item lists change, and a rebuilt item
 * closes the menu it has open. Click lambdas are new on every recomposition, so the items are
 * remembered by what they show and call the latest callbacks.
 */
@Composable
internal fun rememberNativeBarItems(
    backLabel: String,
    onBack: (() -> Unit)?,
    searchLabel: String,
    onSearch: (() -> Unit)?,
    moreLabel: String,
    menu: List<KiraMenuItem>,
): Pair<List<UIKitUIBarButtonItem>, List<UIKitUIBarButtonItem>> {
    val latestBack by rememberUpdatedState(onBack)
    val latestSearch by rememberUpdatedState(onSearch)
    val hasBack = onBack != null
    val hasSearch = onSearch != null
    val menuItems = rememberNativeMenuItems(menu)
    val leading = remember(hasBack, backLabel) {
        if (!hasBack) emptyList() else listOf(
            UIKitUIBarButtonItem(
                image = UIKitImage.SystemName("chevron.backward"),
                accessibilityLabel = backLabel,
                onClick = { latestBack?.invoke() },
            ),
        )
    }
    val trailing = remember(menuItems, moreLabel, hasSearch, searchLabel) {
        buildList {
            add(
                UIKitUIBarButtonItem(
                    image = UIKitImage.SystemName("ellipsis"),
                    accessibilityLabel = moreLabel,
                    menuItems = menuItems,
                ),
            )
            if (hasSearch) {
                add(
                    UIKitUIBarButtonItem(
                        image = UIKitImage.SystemName("magnifyingglass"),
                        accessibilityLabel = searchLabel,
                        onClick = { latestSearch?.invoke() },
                    ),
                )
            }
        }
    }
    return leading to trailing
}

/** Temporary CI diagnostic (audit/ui-ux): logs each change of the native top bar's inputs. */
internal object TopBarDiagnostics {
    private var last: List<Any?> = emptyList()
    private var changes = 0
    fun record(title: String, leading: List<UIKitUIBarButtonItem>, trailing: List<UIKitUIBarButtonItem>, config: Any) {
        if (!nativeBarsAreUIKit) return
        val now = listOf(title, leading, trailing, config)
        if (now.size == last.size && now.indices.all { now[it] == last[it] }) return
        val which = if (last.isEmpty()) "first" else listOf("title", "leading", "trailing", "config").filterIndexed { i, _ -> now[i] != last[i] }.joinToString(",")
        changes++
        println("KIRA-DIAG topbar change #$changes [$which] title=$title trailing=${trailing.size} menu=${trailing.firstOrNull()?.menuItems?.map { it.title }}")
        last = now
    }
}
