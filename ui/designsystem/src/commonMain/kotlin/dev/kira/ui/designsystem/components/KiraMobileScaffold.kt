@file:OptIn(ExperimentalKiraUiApi::class, ExperimentalMaterial3Api::class)

package dev.kira.ui.designsystem.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.kira.ui.kit.theme.Kira
import dev.kira.ui.kit.theme.KiraMotion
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

/** Active conversations place shell actions alongside their editable title. */
val LocalChatHeaderActions = compositionLocalOf<(@Composable () -> Unit)?> { null }

@Composable
internal expect fun SizeNativeBarActions(
    leading: List<UIKitUIBarButtonItem>,
    trailing: List<UIKitUIBarButtonItem>,
    barKey: Any = Unit,
)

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
    threadsLabel: String = "",
    threadsHasAttention: Boolean = false,
    onOpenThreads: (() -> Unit)? = null,
    inlineChatActions: Boolean = false,
    reverseScrollCollapse: Boolean = false,
    scrollResetKey: Any? = null,
    modifier: Modifier = Modifier,
    content: @Composable (Modifier) -> Unit,
) {
    val colors = Kira.colors
    val selectedTab = destinations.firstOrNull { it.selected }?.testTag
    val barState = key(title, selectedTab, showTopBar) { rememberTopAppBarState() }
    LaunchedEffect(scrollResetKey) { barState.heightOffset = 0f }
    val scrollBehavior = TopAppBarDefaults.enterAlwaysScrollBehavior(state = barState)
    var menuOpen by remember(title, showTopBar) { mutableStateOf(false) }
    val inlineActions: (@Composable () -> Unit)? = if (inlineChatActions && showTopBar) {
        {
            androidx.compose.foundation.layout.Row {
                if (onSearch != null) {
                    KiraCircleIconButton(KiraIconKind.SEARCH, searchLabel, onSearch, sizeDp = 36, compact = true, modifier = Modifier.testTag("nav.search"))
                }
                if (menu.isNotEmpty()) Box {
                    KiraCircleIconButton(KiraIconKind.MORE, moreLabel, { menuOpen = true }, sizeDp = 36, compact = true, modifier = Modifier.testTag("shell.more"))
                    KiraMenu(menuOpen, onDismiss = { menuOpen = false }, items = menu)
                }
            }
        }
    } else null
    val collapse = onBack == null
    val materialCollapsed by remember(barState, collapse) {
        derivedStateOf { collapse && !nativeBarsAreUIKit && barState.collapsedFraction >= 0.99f }
    }
    var hiddenOnScroll by remember(title, selectedTab, showTopBar, reverseScrollCollapse, scrollResetKey) { mutableStateOf(false) }
    val density = LocalDensity.current
    val hideThreshold = with(density) { 96.dp.toPx() }
    val revealThreshold = with(density) { 52.dp.toPx() }
    // Observe actual list scroll (consumed delta only, ignoring overscroll bounce) with generous travel
    // thresholds so top chrome hides/reveals deliberately and smoothly instead of popping on small nudges.
    val nativeScroll = remember(title, selectedTab, showTopBar, reverseScrollCollapse, scrollResetKey, hideThreshold, revealThreshold) {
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
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val edgeWidthPx = with(density) { 28.dp.toPx() }
    val backSwipeThresholdPx = with(density) { 64.dp.toPx() }
    val latestBack by rememberUpdatedState(onBack)
    val canSwipeBack = onBack != null
    Box(
        modifier = modifier
            .fillMaxSize()
            .pointerInput(canSwipeBack, isRtl, edgeWidthPx, backSwipeThresholdPx) {
                if (!canSwipeBack) return@pointerInput
                var startedFromEdge = false
                var totalDrag = 0f
                var triggered = false
                detectHorizontalDragGestures(
                    onDragStart = { startOffset ->
                        startedFromEdge = if (isRtl) {
                            startOffset.x >= size.width - edgeWidthPx
                        } else {
                            startOffset.x <= edgeWidthPx
                        }
                        totalDrag = 0f
                        triggered = false
                    },
                    onDragEnd = {
                        startedFromEdge = false
                        totalDrag = 0f
                        triggered = false
                    },
                    onDragCancel = {
                        startedFromEdge = false
                        totalDrag = 0f
                        triggered = false
                    },
                    onHorizontalDrag = { change, dragAmount ->
                        if (!startedFromEdge || triggered) return@detectHorizontalDragGestures
                        if ((modalCount?.intValue ?: 0) > 0) return@detectHorizontalDragGestures
                        val directed = if (isRtl) -dragAmount else dragAmount
                        if (directed > 0f) {
                            totalDrag += directed
                            if (totalDrag >= backSwipeThresholdPx) {
                                triggered = true
                                change.consume()
                                latestBack?.invoke()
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
            containerColor = KiraLayers.canvas,
            contentColor = colors.onSurface,
            contentWindowInsets = WindowInsets.safeDrawing,
            topBar = {
                if (showTopBar && inlineActions == null) {
                    val (leadingItems, trailingItems) = rememberNativeBarItems(
                        backLabel = backLabel,
                        onBack = onBack,
                        searchLabel = searchLabel,
                        onSearch = onSearch,
                        moreLabel = moreLabel,
                        menu = menu,
                        threadsLabel = threadsLabel,
                        onOpenThreads = onOpenThreads,
                    )
                    AdaptiveTopBar(
                        title = {
                            if (!materialCollapsed) {
                                Text(
                                    title,
                                    style = Kira.typography.title.copy(fontSize = 18.sp, lineHeight = 23.sp),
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
                        expandedHeight = with(LocalDensity.current) { maxOf(44.dp, Kira.typography.title.lineHeight.toDp() + 12.dp) },
                        scrollBehavior = scrollBehavior.takeIf { collapse && !reverseScrollCollapse },
                        colors = TopAppBarDefaults.topAppBarColors(
                            containerColor = KiraLayers.canvas,
                            scrolledContainerColor = KiraLayers.canvas,
                            titleContentColor = colors.onSurface,
                        ),
                        iosTitle = title,
                        iosLeadingItems = leadingItems,
                        iosTrailingItems = trailingItems,
                        iosConfiguration = UIKitNavigationBarConfiguration(titleColor = colors.onSurface, tintColor = colors.primary),
                    )
                    if (nativeBarsAreUIKit) {
                        SizeNativeBarActions(leadingItems, trailingItems, barKey = title to colors.isDark)
                        SyncNativeBarHidden(false)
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
            val bottomInset = guaranteedOverlay.calculateBottomPadding()
            val imeBottom = WindowInsets.ime.asPaddingValues().calculateBottomPadding()
            // On Android/Desktop the Material NavigationBar is opaque (not floating translucent glass like iOS UITabBar),
            // so reserve its height on content when the IME is closed so scroll-into-view and TalkBack never park items under it.
            val opaqueBottomBarPadding = if (!nativeBarsAreUIKit && destinations.isNotEmpty() && imeBottom == 0.dp) {
                bottomInset
            } else {
                0.dp
            }
            val publishedOverlay = if (opaqueBottomBarPadding > 0.dp) {
                PaddingValues(
                    start = guaranteedOverlay.calculateStartPadding(layoutDirection),
                    end = guaranteedOverlay.calculateEndPadding(layoutDirection),
                    top = topInset,
                    bottom = 0.dp,
                )
            } else {
                guaranteedOverlay
            }
            val toolbarVisible = showTopBar && inlineActions == null && topInset > 0.dp && !hiddenOnScroll && !materialCollapsed
            val scrolledUnderStatusBar = (hiddenOnScroll || materialCollapsed) && statusTop > 0.dp
            val scrimAlphaState = animateFloatAsState(
                targetValue = if (toolbarVisible || statusTop > 0.dp) 1f else 0f,
                animationSpec = tween(durationMillis = KiraMotion.MEDIUM_MS, easing = KiraMotion.EasingEmphasized),
                label = "top-bar-scrim",
            )
            // Keep the top bar backdrop opaque/frosted through `topInset` (fading smoothly over an
            // extra 10.dp below) so scrolled content never visually collides behind top bar icons.
            val scrimHeight = when {
                toolbarVisible -> topInset + 10.dp
                scrolledUnderStatusBar -> statusTop + 12.dp
                statusTop > 0.dp -> statusTop
                else -> 0.dp
            }
            val solidStop = if (scrimHeight > 0.dp) {
                when {
                    toolbarVisible -> (topInset / scrimHeight).coerceIn(0.82f, 0.92f)
                    scrolledUnderStatusBar -> (statusTop / scrimHeight).coerceIn(0.55f, 0.85f)
                    else -> 0.85f
                }
            } else {
                0.85f
            }
            val canvasColor = KiraLayers.canvas
            val topScrimBrush = remember(canvasColor, solidStop) {
                Brush.verticalGradient(
                    0.0f to canvasColor,
                    solidStop to canvasColor,
                    (solidStop + (1f - solidStop) * 0.5f) to canvasColor.copy(alpha = 0.55f),
                    1.0f to Color.Transparent,
                )
            }
            val showTopScrim by remember { derivedStateOf { scrimAlphaState.value > 0.01f } }
            CompositionLocalProvider(
                LocalChatHeaderActions provides inlineActions,
                LocalKiraOverlayInsets provides publishedOverlay,
                LocalKiraChromeHidden provides (hiddenOnScroll || materialCollapsed),
            ) {
                Box(modifier = Modifier.fillMaxSize()) {
                    content(
                        Modifier
                            .fillMaxSize()
                            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                            .padding(bottom = opaqueBottomBarPadding),
                    )
                    if (showTopScrim && scrimHeight > 0.dp) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopCenter)
                                .fillMaxWidth()
                                .height(scrimHeight)
                                .graphicsLayer { alpha = scrimAlphaState.value }
                                .background(topScrimBrush),
                        )
                    }
                    if (!nativeBarsAreUIKit && destinations.isEmpty() && navBottom > 0.dp && imeBottom == 0.dp) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .fillMaxWidth()
                                .height(navBottom + 14.dp)
                                .background(
                                    Brush.verticalGradient(
                                        0.0f to Color.Transparent,
                                        0.28f to KiraLayers.canvas.copy(alpha = 0.88f),
                                        0.55f to KiraLayers.canvas,
                                        1.0f to KiraLayers.canvas,
                                    ),
                                ),
                        )
                    }
                    if (nativeBarsAreUIKit && destinations.isNotEmpty() && bottomInset > 0.dp) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .fillMaxWidth()
                                .height(bottomInset + 18.dp)
                                .background(
                                    Brush.verticalGradient(
                                        0.0f to Color.Transparent,
                                        0.38f to KiraLayers.canvas.copy(alpha = 0.72f),
                                        0.76f to KiraLayers.canvas.copy(alpha = 0.92f),
                                        1.0f to KiraLayers.canvas.copy(alpha = 0.98f),
                                    ),
                                ),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MobileTabs(destinations: List<KiraNavDestination>, compactLabels: Boolean) {
    val colors = Kira.colors
    val nativeItems = remember(destinations) {
        destinations.map { tab ->
            val (unselectedSymbol, selectedSymbol) = when (tab.icon) {
                KiraIconKind.HOME -> "house" to "house.fill"
                KiraIconKind.CHAT -> "bubble.left.and.bubble.right" to "bubble.left.and.bubble.right.fill"
                KiraIconKind.THREADS -> "bubble.left.and.bubble.right" to "bubble.left.and.bubble.right.fill"
                KiraIconKind.MEMORY -> "brain" to "brain.fill"
                KiraIconKind.MACHINES -> "desktopcomputer" to "desktopcomputer"
                KiraIconKind.SETTINGS -> "gearshape" to "gearshape.fill"
                KiraIconKind.INBOX -> if (tab.badgeDot) "tray.full" to "tray.full.fill" else "tray" to "tray.fill"
                else -> tab.icon.iosSymbol to tab.icon.iosSymbol
            }
            UIKitUITabBarItem(
                title = tab.label,
                image = UIKitImage.SystemName(unselectedSymbol),
                selectedImage = UIKitImage.SystemName(selectedSymbol),
            )
        }
    }
    AdaptiveNavigationBar(
        modifier = Modifier.testTag("nav.floating-bar"),
        containerColor = KiraLayers.card,
        contentColor = colors.onSurfaceVariant,
        tonalElevation = 0.dp,
        iosItems = nativeItems,
        iosSelectedIndex = destinations.indexOfFirst { it.selected },
        iosOnItemSelected = { destinations.getOrNull(it)?.onClick?.invoke() },
        iosConfiguration = UIKitTabBarConfiguration(
            selectedItemColor = colors.primary,
            unselectedItemColor = colors.onSurfaceVariant,
        ),
    ) {
        destinations.forEach { tab ->
            key(tab.testTag) {
                val tint = if (tab.selected) colors.primary else colors.onSurfaceVariant
                NavigationBarItem(
                    selected = tab.selected,
                    onClick = tab.onClick,
                    modifier = Modifier.testTag(tab.testTag),
                    icon = {
                        Box(contentAlignment = Alignment.TopEnd) {
                            KiraVectorIcon(tab.icon, tint, size = 22.dp)
                            if (tab.badgeDot && !tab.selected) {
                                Box(
                                    Modifier
                                        .size(6.dp)
                                        .clip(CircleShape)
                                        .background(colors.primary)
                                        .testTag("${tab.testTag}.badge"),
                                )
                            }
                        }
                    },
                    label = {
                        Text(
                            text = tab.label,
                            style = if (destinations.size >= 5) {
                                Kira.typography.caption.copy(fontSize = 10.5.sp, letterSpacing = (-0.2).sp)
                            } else {
                                Kira.typography.caption
                            },
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    alwaysShowLabel = !compactLabels,
                    colors = NavigationBarItemDefaults.colors(
                        selectedIconColor = colors.primary,
                        selectedTextColor = colors.primary,
                        indicatorColor = colors.primary.copy(alpha = if (colors.isDark) 0.18f else 0.12f),
                        unselectedIconColor = colors.onSurfaceVariant,
                        unselectedTextColor = colors.onSurfaceVariant,
                    ),
                )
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
    threadsLabel: String = "",
    onOpenThreads: (() -> Unit)? = null,
): Pair<List<UIKitUIBarButtonItem>, List<UIKitUIBarButtonItem>> {
    val latestBack by rememberUpdatedState(onBack)
    val latestSearch by rememberUpdatedState(onSearch)
    val latestThreads by rememberUpdatedState(onOpenThreads)
    val handleBack: () -> Unit = remember { { latestBack?.invoke() } }
    val handleThreads: () -> Unit = remember { { latestThreads?.invoke() } }
    // Use a physical SF Symbol so its direction follows the app's layout direction.
    val backSymbol = if (onBack != null) {
        when (LocalLayoutDirection.current) {
            LayoutDirection.Ltr -> "chevron.left"
            LayoutDirection.Rtl -> "chevron.right"
        }
    } else null
    val hasSearch = onSearch != null
    val hasThreads = onOpenThreads != null
    val menuItems = rememberNativeMenuItems(menu)
    val leading = remember(backSymbol, backLabel) {
        if (backSymbol != null) {
            listOf(
                UIKitUIBarButtonItem(
                    image = UIKitImage.SystemName(backSymbol),
                    accessibilityLabel = backLabel,
                    onClick = handleBack,
                ),
            )
        } else {
            emptyList()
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
