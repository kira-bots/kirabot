@file:OptIn(ExperimentalKiraUiApi::class, ExperimentalMaterial3Api::class)

package dev.kira.ui.designsystem.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.compositionLocalOf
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import dev.kira.ui.designsystem.theme.Kira
import dev.kira.ui.designsystem.theme.KiraMotion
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

/**
 * Floating top/bottom bar insets published by [KiraMobileScaffold] so scrollable screens run edge-to-edge
 * underneath the translucent top chrome instead of being hard-clipped below a static bar.
 */
val LocalKiraOverlayInsets = compositionLocalOf { PaddingValues(0.dp) }

/**
 * True when the user has scrolled into content and collapsible top chrome should compact/tuck away.
 */
val LocalKiraChromeHidden = compositionLocalOf { false }

@Composable
internal expect fun SizeNativeBarActions(leading: List<UIKitUIBarButtonItem>, trailing: List<UIKitUIBarButtonItem>)

@Composable
internal expect fun SyncNativeBarHidden(hidden: Boolean)

/** AdaptiveScaffold owns system and native-bar insets. Content runs full-bleed behind floating top chrome. */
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
    destinations: List<KiraNavDestination> = emptyList(),
    compactTabLabels: Boolean = false,
    drawerLabel: String = "",
    closeDrawerLabel: String = "",
    drawerOpen: Boolean = false,
    drawerHasBadge: Boolean = false,
    onOpenDrawer: (() -> Unit)? = null,
    onCloseDrawer: () -> Unit = {},
    drawerContent: (@Composable () -> Unit)? = null,
    threadsLabel: String = "",
    threadsHasAttention: Boolean = false,
    onOpenThreads: (() -> Unit)? = null,
    reverseScrollCollapse: Boolean = false,
    content: @Composable (Modifier) -> Unit,
) {
    val colors = Kira.colors
    val selectedTab = destinations.firstOrNull { it.selected }?.testTag
    val barState = key(title, selectedTab, showTopBar) { rememberTopAppBarState() }
    val scrollBehavior = TopAppBarDefaults.enterAlwaysScrollBehavior(state = barState)
    var menuOpen by remember(title, showTopBar) { mutableStateOf(false) }
    val collapse = onBack == null
    val materialCollapsed by remember(barState, collapse) {
        derivedStateOf { collapse && !nativeBarsAreUIKit && barState.collapsedFraction >= 0.99f }
    }
    var hiddenOnScroll by remember(title, selectedTab, showTopBar, reverseScrollCollapse) { mutableStateOf(false) }
    val hideThreshold = with(LocalDensity.current) { 96.dp.toPx() }
    val revealThreshold = with(LocalDensity.current) { 52.dp.toPx() }
    // Observe actual list scroll (consumed delta only, ignoring overscroll bounce) with generous travel
    // thresholds so top chrome hides/reveals deliberately and smoothly instead of popping on small nudges.
    val nativeScroll = remember(title, selectedTab, showTopBar, reverseScrollCollapse, hideThreshold, revealThreshold) {
        object : NestedScrollConnection {
            var travel = 0f
            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput && consumed.y != 0f) {
                    // Normalize so negative `dir` always means "scrolling deeper into content" (collapse chrome)
                    // and positive `dir` means "scrolling back toward anchor" (reveal chrome).
                    val dir = if (reverseScrollCollapse) -consumed.y else consumed.y
                    if (dir * travel < 0f) travel = 0f
                    travel = (travel + dir).coerceIn(-hideThreshold, revealThreshold)
                    if (!hiddenOnScroll && travel <= -hideThreshold) {
                        hiddenOnScroll = true
                        travel = 0f
                    } else if (hiddenOnScroll && travel >= revealThreshold) {
                        hiddenOnScroll = false
                        travel = 0f
                    }
                }
                return Offset.Zero
            }
        }
    }
    val modalCount = LocalKiraModalCount.current
    DisposableEffect(drawerOpen) {
        if (drawerOpen) {
            modalCount?.let { it.intValue++ }
            onDispose { modalCount?.let { it.intValue = (it.intValue - 1).coerceAtLeast(0) } }
        } else {
            onDispose {}
        }
    }
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val swipeThresholdPx = with(LocalDensity.current) { 52.dp.toPx() }
    val latestOpenDrawer by rememberUpdatedState(onOpenDrawer)
    val latestCloseDrawer by rememberUpdatedState(onCloseDrawer)
    val canSwipeOpenDrawer = drawerContent != null && !drawerOpen && onOpenDrawer != null && onBack == null
    Box(
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(canSwipeOpenDrawer, isRtl, swipeThresholdPx) {
                if (!canSwipeOpenDrawer) return@pointerInput
                var totalDrag = 0f
                var triggered = false
                detectHorizontalDragGestures(
                    onDragStart = {
                        totalDrag = 0f
                        triggered = false
                    },
                    onDragEnd = {
                        totalDrag = 0f
                        triggered = false
                    },
                    onDragCancel = {
                        totalDrag = 0f
                        triggered = false
                    },
                    onHorizontalDrag = { _, dragAmount ->
                        if (triggered) return@detectHorizontalDragGestures
                        val directed = if (isRtl) -dragAmount else dragAmount
                        if (directed > 0f) {
                            totalDrag += directed
                            if (totalDrag >= swipeThresholdPx) {
                                triggered = true
                                latestOpenDrawer?.invoke()
                            }
                        } else {
                            totalDrag = (totalDrag + directed).coerceAtLeast(0f)
                        }
                    },
                )
            },
    ) {
        AdaptiveScaffold(
            modifier = Modifier.fillMaxSize().then(
                when {
                    !collapse -> Modifier
                    nativeBarsAreUIKit -> Modifier.nestedScroll(nativeScroll)
                    else -> Modifier.nestedScroll(nativeScroll).nestedScroll(scrollBehavior.nestedScrollConnection)
                },
            ),
            containerColor = colors.surface,
            contentColor = colors.onSurface,
            contentWindowInsets = WindowInsets.safeDrawing,
            topBar = {
                if (showTopBar && !(nativeBarsAreUIKit && drawerOpen)) {
                    val (leadingItems, trailingItems) = rememberNativeBarItems(
                        backLabel = backLabel,
                        onBack = onBack,
                        searchLabel = searchLabel,
                        onSearch = onSearch,
                        moreLabel = moreLabel,
                        menu = menu,
                        drawerLabel = drawerLabel,
                        onOpenDrawer = if (onBack == null) onOpenDrawer else null,
                        threadsLabel = threadsLabel,
                        onOpenThreads = onOpenThreads,
                    )
                    AdaptiveTopBar(
                        title = {
                            if (!materialCollapsed) {
                                Text(
                                    title,
                                    style = Kira.typography.title,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.fillMaxWidth().testTag("kira.placeholder"),
                                )
                            }
                        },
                        navigationIcon = {
                            if (onBack != null) {
                                KiraCircleIconButton(KiraIconKind.BACK, backLabel, onBack, modifier = Modifier.testTag("shell.back"))
                            } else if (onOpenDrawer != null && !materialCollapsed) {
                                Box(contentAlignment = Alignment.TopEnd) {
                                    KiraCircleIconButton(
                                        KiraIconKind.MENU,
                                        drawerLabel.ifBlank { moreLabel },
                                        onOpenDrawer,
                                        modifier = Modifier.testTag("shell.drawer"),
                                    )
                                    if (drawerHasBadge) {
                                        Box(
                                            modifier = Modifier
                                                .padding(top = 6.dp, end = 6.dp)
                                                .size(7.dp)
                                                .clip(CircleShape)
                                                .background(colors.primary),
                                        )
                                    }
                                }
                            }
                        },
                        actions = {
                            if (!materialCollapsed && onOpenThreads != null) {
                                Box(contentAlignment = Alignment.TopEnd) {
                                    KiraCircleIconButton(
                                        KiraIconKind.THREADS,
                                        threadsLabel.ifBlank { moreLabel },
                                        onOpenThreads,
                                        modifier = Modifier.testTag("nav.threads"),
                                    )
                                    if (threadsHasAttention) {
                                        Box(
                                            modifier = Modifier
                                                .padding(top = 6.dp, end = 6.dp)
                                                .size(7.dp)
                                                .clip(CircleShape)
                                                .background(colors.primary)
                                                .testTag("nav.threads.badge"),
                                        )
                                    }
                                }
                            }
                            if (!materialCollapsed && onSearch != null) {
                                KiraCircleIconButton(KiraIconKind.SEARCH, searchLabel, onSearch, modifier = Modifier.testTag("nav.search"))
                            }
                            if (!materialCollapsed && menu.isNotEmpty()) Box {
                                KiraCircleIconButton(
                                    KiraIconKind.MORE, moreLabel, { menuOpen = true },
                                    modifier = Modifier.testTag("shell.more"),
                                )
                                KiraMenu(menuOpen, onDismiss = { menuOpen = false }, items = menu)
                            }
                        },
                        expandedHeight = with(LocalDensity.current) { maxOf(48.dp, Kira.typography.title.lineHeight.toDp() + 12.dp) },
                        scrollBehavior = scrollBehavior.takeIf { collapse && !reverseScrollCollapse },
                        colors = TopAppBarDefaults.topAppBarColors(
                            containerColor = colors.surface.copy(alpha = 0.84f),
                            scrolledContainerColor = colors.surface.copy(alpha = 0.88f),
                            titleContentColor = colors.onSurface,
                        ),
                        iosTitle = title,
                        iosLeadingItems = leadingItems,
                        iosTrailingItems = trailingItems,
                        iosConfiguration = UIKitNavigationBarConfiguration(titleColor = colors.onSurface, tintColor = colors.primary),
                    )
                    if (nativeBarsAreUIKit) {
                        SizeNativeBarActions(leadingItems, trailingItems)
                        SyncNativeBarHidden(collapse && hiddenOnScroll)
                    }
                }
            },
            bottomBar = {
                if (destinations.isNotEmpty()) MobileTabs(destinations, compactTabLabels)
            },
        ) { inner: PaddingValues ->
            val layoutDirection = LocalLayoutDirection.current
            val statusTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
            val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
            val safePadding = WindowInsets.safeDrawing.asPaddingValues()
            val guaranteedOverlay = PaddingValues(
                start = maxOf(inner.calculateStartPadding(layoutDirection), safePadding.calculateStartPadding(layoutDirection)),
                end = maxOf(inner.calculateEndPadding(layoutDirection), safePadding.calculateEndPadding(layoutDirection)),
                top = maxOf(inner.calculateTopPadding(), statusTop),
                bottom = maxOf(inner.calculateBottomPadding(), navBottom),
            )
            val topInset = guaranteedOverlay.calculateTopPadding()
            val scrimAlpha by animateFloatAsState(
                targetValue = if (showTopBar && topInset > 0.dp && !hiddenOnScroll && !materialCollapsed) 1f else 0f,
                animationSpec = tween(durationMillis = 300, easing = FastOutSlowInEasing),
                label = "top-bar-scrim",
            )
            CompositionLocalProvider(
                LocalKiraOverlayInsets provides guaranteedOverlay,
                LocalKiraChromeHidden provides (hiddenOnScroll || materialCollapsed),
            ) {
                Box(modifier = Modifier.fillMaxSize()) {
                    content(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)))
                    if (scrimAlpha > 0.01f && topInset > 0.dp) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopCenter)
                                .fillMaxWidth()
                                .height(topInset + 10.dp)
                                .background(
                                    Brush.verticalGradient(
                                        0.0f to colors.surface.copy(alpha = 0.90f * scrimAlpha),
                                        0.68f to colors.surface.copy(alpha = 0.52f * scrimAlpha),
                                        1.0f to Color.Transparent,
                                    ),
                                ),
                        )
                    }
                }
            }
        }

        if (drawerContent != null) {
            AnimatedVisibility(
                visible = drawerOpen,
                enter = fadeIn(tween(KiraMotion.SHORT_MS)),
                exit = fadeOut(tween(KiraMotion.SHORT_MS)),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.42f))
                        .testTag("shell.drawer.scrim")
                        .kiraActionSemantics(
                            closeDrawerLabel.ifBlank { backLabel },
                            Role.Button,
                            onClick = onCloseDrawer,
                        )
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = onCloseDrawer,
                        ),
                )
            }
            AnimatedVisibility(
                visible = drawerOpen,
                enter = slideInHorizontally(tween(KiraMotion.MEDIUM_MS)) { width -> if (isRtl) width else -width },
                exit = slideOutHorizontally(tween(KiraMotion.SHORT_MS)) { width -> if (isRtl) width else -width },
                modifier = Modifier.align(Alignment.CenterStart),
            ) {
                Surface(
                    modifier = Modifier
                        .fillMaxHeight()
                        .widthIn(min = 260.dp, max = 312.dp)
                        .pointerInput(isRtl, swipeThresholdPx) {
                            var totalDrag = 0f
                            var triggered = false
                            detectHorizontalDragGestures(
                                onDragStart = {
                                    totalDrag = 0f
                                    triggered = false
                                },
                                onDragEnd = {
                                    totalDrag = 0f
                                    triggered = false
                                },
                                onDragCancel = {
                                    totalDrag = 0f
                                    triggered = false
                                },
                                onHorizontalDrag = { _, dragAmount ->
                                    if (triggered) return@detectHorizontalDragGestures
                                    val directed = if (isRtl) dragAmount else -dragAmount
                                    if (directed > 0f) {
                                        totalDrag += directed
                                        if (totalDrag >= swipeThresholdPx) {
                                            triggered = true
                                            latestCloseDrawer()
                                        }
                                    } else {
                                        totalDrag = (totalDrag + directed).coerceAtLeast(0f)
                                    }
                                },
                            )
                        }
                        .testTag("shell.drawer.panel"),
                    color = colors.surfaceVariant,
                    contentColor = colors.onSurface,
                    shadowElevation = 8.dp,
                ) {
                    Box(modifier = Modifier.fillMaxSize().safeDrawingPadding()) {
                        drawerContent()
                    }
                }
            }
        }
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
    drawerLabel: String = "",
    onOpenDrawer: (() -> Unit)? = null,
    threadsLabel: String = "",
    onOpenThreads: (() -> Unit)? = null,
): Pair<List<UIKitUIBarButtonItem>, List<UIKitUIBarButtonItem>> {
    val latestBack by rememberUpdatedState(onBack)
    val latestSearch by rememberUpdatedState(onSearch)
    val latestDrawer by rememberUpdatedState(onOpenDrawer)
    val latestThreads by rememberUpdatedState(onOpenThreads)
    val handleBack: () -> Unit = remember { { latestBack?.invoke() } }
    val handleDrawer: () -> Unit = remember { { latestDrawer?.invoke() } }
    val handleThreads: () -> Unit = remember { { latestThreads?.invoke() } }
    // Use a physical SF Symbol so its direction follows the app's layout direction.
    val backSymbol = if (onBack != null) {
        when (LocalLayoutDirection.current) {
            LayoutDirection.Ltr -> "chevron.left"
            LayoutDirection.Rtl -> "chevron.right"
        }
    } else null
    val hasDrawer = onBack == null && onOpenDrawer != null
    val hasSearch = onSearch != null
    val hasThreads = onOpenThreads != null
    val menuItems = rememberNativeMenuItems(menu)
    val leading = remember(backSymbol, backLabel, hasDrawer, drawerLabel) {
        when {
            backSymbol != null -> listOf(
                UIKitUIBarButtonItem(
                    image = UIKitImage.SystemName(backSymbol),
                    accessibilityLabel = backLabel,
                    onClick = handleBack,
                ),
            )
            hasDrawer -> listOf(
                UIKitUIBarButtonItem(
                    image = UIKitImage.SystemName("line.3.horizontal"),
                    accessibilityLabel = drawerLabel.ifBlank { moreLabel },
                    onClick = handleDrawer,
                ),
            )
            else -> emptyList()
        }
    }
    val trailing = remember(menuItems, moreLabel, hasSearch, searchLabel, hasThreads, threadsLabel) {
        buildList {
            if (menuItems.isNotEmpty()) {
                add(
                    UIKitUIBarButtonItem(
                        image = UIKitImage.SystemName("ellipsis"),
                        accessibilityLabel = moreLabel,
                        menuItems = menuItems,
                    ),
                )
            }
            if (hasSearch) {
                add(
                    UIKitUIBarButtonItem(
                        image = UIKitImage.SystemName("magnifyingglass"),
                        accessibilityLabel = searchLabel,
                        onClick = { latestSearch?.invoke() },
                    ),
                )
            }
            if (hasThreads) {
                add(
                    UIKitUIBarButtonItem(
                        image = UIKitImage.SystemName("list.bullet.indent"),
                        accessibilityLabel = threadsLabel.ifBlank { moreLabel },
                        onClick = handleThreads,
                    ),
                )
            }
        }
    }
    return leading to trailing
}
