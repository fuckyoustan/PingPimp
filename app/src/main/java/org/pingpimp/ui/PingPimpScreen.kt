package org.pingpimp.ui

import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ShortNavigationBar
import androidx.compose.material3.ShortNavigationBarItem
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.pingpimp.MainViewModel
import org.pingpimp.R

private enum class Dest(@StringRes val label: Int, @DrawableRes val icon: Int) {
    HOME(R.string.nav_home, R.drawable.ic_home),
    TWEAKS(R.string.nav_tweaks, R.drawable.ic_tune),
    MERGE(R.string.nav_merge, R.drawable.ic_merge),
    APPS(R.string.nav_apps, R.drawable.ic_apps),
    SETTINGS(R.string.nav_settings, R.drawable.ic_settings),
}

/* ------------------------------------------------------- Sub-screen routes */

/** AZenith's About subscreen, opened from the Settings tab. */
private const val ROUTE_ABOUT = "about"

/** The support subscreen, opened from the Home tab. */
private const val ROUTE_SUPPORT = "support"

/** The per-app subscreen; the package name rides after the prefix. */
private const val ROUTE_APP_PREFIX = "app/"

@Composable
fun PingPimpScreen(vm: MainViewModel, onToggleMerge: () -> Unit) {
    var dest by rememberSaveable { mutableStateOf(Dest.HOME) }
    // One open sub-screen at a time, AZenith-style: a plain route string is
    // all the stack this app needs, and it survives rotation for free.
    var subRoute by rememberSaveable { mutableStateOf<String?>(null) }
    val onCloseSub: () -> Unit = { subRoute = null }
    val config by vm.config.collectAsState()
    val scroll = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()

    // The system back gesture pops the open sub-screen first; only when none
    // is open does it leave the app, the way AZenith's back stack behaves.
    BackHandler(enabled = subRoute != null, onBack = onCloseSub)

    // Push depth: while a sub-screen stands over the tab, the tab recedes a
    // little and dims under a scrim — AZenith's layering, minus its blur. The
    // value rides the M3E default spatial spring, the same one the covering
    // screen lands with, so the tab settles back exactly as the window clears it.
    val depth by animateFloatAsState(
        targetValue = if (subRoute != null) 1f else 0f,
        animationSpec = ExpressiveMotion.defaultSpatialSpec(),
        label = "subDepth",
    )

    // The floating pill tucks away while the user scrolls down and returns
    // as soon as they scroll back up — the WebUI floating nav behavior.
    var navHidden by remember { mutableStateOf(false) }
    val navScrollConnection = remember {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput && available.y < -6f) navHidden = true
                return Offset.Zero
            }

            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput && available.y > 6f) navHidden = false
                return Offset.Zero
            }
        }
    }

    // The tab window sits under everything: while a sub-screen is pushed the
    // whole window — bar and all — recedes 12% at 0.95 scale, the way
    // AZenith's behind screen gives ground to the one arriving over it. The
    // root paints the surface color so the receded edges never flash a
    // different shade.
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface),
    ) {
        Scaffold(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    translationX = -size.width * 0.12f * depth
                    val recede = 1f - 0.05f * depth
                    scaleX = recede
                    scaleY = recede
                }
                .nestedScroll(scroll.nestedScrollConnection)
                .then(if (config.floatingNav) Modifier.nestedScroll(navScrollConnection) else Modifier),
            topBar = {
                // The tab's own bar; a pushed sub-screen brings its own chrome
                // over the whole window instead of borrowing this one.
                LargeFlexibleTopAppBar(
                    title = {
                        Text(stringResource(if (dest == Dest.HOME) R.string.app_name else dest.label))
                    },
                    scrollBehavior = scroll,
                )
            },
            bottomBar = {
                // The nav bar steps aside while a sub-screen is open — AZenith's
                // subscreens own the whole window — and returns with the bar's
                // usual fade-through when it closes.
                AnimatedVisibility(
                    visible = subRoute == null,
                    enter = fadeIn(tween(Motion.DurationShort4, easing = Motion.EmphasizedDecelerate)) +
                        slideInVertically(tween(Motion.DurationMedium2, easing = Motion.EmphasizedDecelerate)) { it / 2 },
                    exit = fadeOut(tween(Motion.DurationShort4, easing = Motion.EmphasizedAccelerate)) +
                        slideOutVertically(tween(Motion.DurationMedium2, easing = Motion.EmphasizedAccelerate)) { it / 2 },
                ) {
                    // WebUI Task 29: switching nav modes is a fade-through — the bar
                    // fades out fast (accelerating), the next one settles in gently
                    // (decelerating) with a slight scale, since the two geometries
                    // do not interpolate.
                    AnimatedContent(
                        targetState = config.floatingNav,
                        transitionSpec = {
                            val enter = fadeIn(tween(250, easing = Motion.EmphasizedDecelerate)) +
                                scaleIn(initialScale = 0.96f, animationSpec = tween(250, easing = Motion.EmphasizedDecelerate))
                            val exit = fadeOut(tween(120, easing = Motion.EmphasizedAccelerate)) +
                                scaleOut(targetScale = 0.96f, animationSpec = tween(120, easing = Motion.EmphasizedAccelerate))
                            (enter togetherWith exit).using(SizeTransform(clip = false))
                        },
                        label = "navMode",
                    ) { floating ->
                        if (floating) {
                            FloatingNav(dest, navHidden, onDest = { dest = it })
                        } else {
                            BottomNav(dest, onDest = { dest = it })
                        }
                    }
                }
            },
        ) { pad ->
            // Screen changes keep AZenith's push/pop language (upstream
            // Transitions.kt) but leaner: the arriving tab still enters with a
            // slide and a depth scale while the leaving one recedes in parallax,
            // at 350ms instead of 450, a third of the width instead of half, and
            // the scale rides on the entering screen only — one animated
            // transform fewer per frame and a shorter overlap of both screens.
            AnimatedContent(
                targetState = dest,
                modifier = Modifier,
                transitionSpec = {
                    val forward = initialState.ordinal < targetState.ordinal
                    val enter = slideInHorizontally(
                        animationSpec = tween(Motion.TabTransition, easing = Motion.ZenithDecelerate),
                        initialOffsetX = { if (forward) it / 3 else -it / 6 },
                    ) + scaleIn(
                        animationSpec = tween(Motion.TabTransition, easing = Motion.ZenithDecelerate),
                        initialScale = if (forward) 0.94f else 0.97f,
                    ) + fadeIn(
                        animationSpec = tween(Motion.TabTransition / 2, easing = Motion.EmphasizedAccelerate),
                    )
                    val exit = slideOutHorizontally(
                        animationSpec = tween(Motion.TabTransition, easing = Motion.EmphasizedAccelerate),
                        targetOffsetX = { if (forward) -it / 6 else it / 3 },
                    ) + fadeOut(
                        animationSpec = tween(Motion.TabTransition / 2, easing = Motion.EmphasizedAccelerate),
                    )
                    (enter togetherWith exit).using(SizeTransform(clip = false))
                },
                label = "screen",
            ) { d ->
                when (d) {
                    Dest.HOME -> HomeScreen(
                        vm,
                        onRecheckRoot = { vm.recheckRoot() },
                        onOpenSupport = { subRoute = ROUTE_SUPPORT },
                        pad,
                    )
                    Dest.TWEAKS -> TweaksScreen(vm, pad)
                    Dest.MERGE -> MergeScreen(vm, onToggleMerge, pad)
                    Dest.APPS -> AppsScreen(
                        vm,
                        onOpenApp = { subRoute = ROUTE_APP_PREFIX + it },
                        pad,
                    )
                    Dest.SETTINGS -> SettingsScreen(
                        vm,
                        onOpenAbout = { subRoute = ROUTE_ABOUT },
                        pad,
                    )
                }
            }
        }

        // The dim over the receded tab — AZenith dims the covered screen for
        // the whole life of the push; here it only ever shows during the slide,
        // while the covering screen has not yet cleared the left half.
        if (depth > 0.01f) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer { alpha = 0.4f * depth }
                    .background(MaterialTheme.colorScheme.scrim),
            )
        }

        SubScreenStack(route = subRoute, vm = vm, onClose = onCloseSub)
    }
}

/**
 * The open sub-screen, pushed over the whole window. Keying [AnimatedContent]
 * on the nullable route keeps the exiting screen alive for its whole slide-out
 * while the closed state composes nothing, so no "last route" bookkeeping is
 * needed. Each screen owns its window — opaque surface, its own top bar — and
 * the motion is M3E all the way: the arriving screen comes from half the
 * width with a 0.92 depth scale on the expressive default spatial spring, and
 * the close whips out on the fast spatial spring with the effects fade
 * covering the settle — the same springs `MotionScheme.expressive()` ships.
 */
@Composable
private fun SubScreenStack(route: String?, vm: MainViewModel, onClose: () -> Unit) {
    AnimatedContent(
        targetState = route,
        modifier = Modifier.fillMaxSize(),
        transitionSpec = {
            if (targetState != null) {
                // Push: half-width travel and depth scale-up on the M3E default
                // spatial spring — the arrival lands with the expressive settle
                // instead of a timed curve; the empty closed layer just clears.
                (slideInHorizontally(
                    animationSpec = ExpressiveMotion.defaultSpatialSpec(),
                    initialOffsetX = { it / 2 },
                ) + scaleIn(
                    animationSpec = ExpressiveMotion.defaultSpatialSpec(),
                    initialScale = 0.92f,
                ) + fadeIn(
                    animationSpec = ExpressiveMotion.fastEffectsSpec(),
                ))
                    .togetherWith(fadeOut(tween(0)))
                    .using(SizeTransform(clip = false))
            } else {
                // Pop (the close): the sub-screen whips out at the M3E fast
                // spatial spring's 800 stiffness with a hair of overshoot, the
                // critically damped fade already covering the settle as it
                // lands, uncovering the untouched tab beneath it.
                (fadeIn(tween(0)))
                    .togetherWith(
                        slideOutHorizontally(
                            animationSpec = ExpressiveMotion.fastSpatialSpec(),
                            targetOffsetX = { it / 2 },
                        ) + scaleOut(
                            animationSpec = ExpressiveMotion.fastSpatialSpec(),
                            targetScale = 0.92f,
                        ) + fadeOut(
                            animationSpec = ExpressiveMotion.defaultEffectsSpec(),
                        ),
                    )
                    .using(SizeTransform(clip = false))
            }
        },
        label = "subScreen",
    ) { r ->
        if (r != null) {
            when {
                r == ROUTE_ABOUT -> AboutScreen(onBack = onClose)
                r == ROUTE_SUPPORT -> SupportScreen(onBack = onClose)
                r.startsWith(ROUTE_APP_PREFIX) -> AppDetailScreen(vm, r.removePrefix(ROUTE_APP_PREFIX), onBack = onClose)
            }
        }
    }
}

/** The fixed M3E navigation bar — the app's default look. */
@Composable
private fun BottomNav(dest: Dest, onDest: (Dest) -> Unit) {
    ShortNavigationBar {
        Dest.entries.forEach { d ->
            ShortNavigationBarItem(
                selected = d == dest,
                onClick = { onDest(d) },
                icon = { Icon(painterResource(d.icon), contentDescription = null) },
                label = { Text(stringResource(d.label)) },
            )
        }
    }
}

/**
 * The floating navigation bar, restyled after AZenith's floating bar: a
 * stadium surface on `surfaceContainer` that hugs its own tabs instead of
 * filling the window — icon-only pills at rest, the selected pill filling
 * with the primary color and opening its label beside the icon — lifted by
 * an 8dp shadow and kept clear of the gesture area. It still tucks away on
 * a downward scroll and returns on the next upward one.
 */
@Composable
private fun FloatingNav(dest: Dest, hidden: Boolean, onDest: (Dest) -> Unit) {
    val tuck by animateFloatAsState(
        targetValue = if (hidden) 1f else 0f,
        animationSpec = tween(Motion.DurationMedium2, easing = Motion.Emphasized),
        label = "navTuck",
    )
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .graphicsLayer {
                translationY = tuck * (size.height + 40.dp.toPx())
            }
            .padding(vertical = 20.dp),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            shape = RoundedCornerShape(percent = 50),
            color = MaterialTheme.colorScheme.surfaceContainer,
            shadowElevation = 8.dp,
            modifier = Modifier
                .wrapContentWidth()
                .widthIn(max = 600.dp),
        ) {
            Row(
                modifier = Modifier.padding(start = 14.dp, top = 10.dp, end = 14.dp, bottom = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Dest.entries.forEach { d ->
                    FloatingNavItem(
                        d = d,
                        selected = d == dest,
                        onClick = { onDest(d) },
                    )
                }
            }
        }
    }
}

/**
 * One AZenith-style nav pill: a 48dp stadium that fills with the primary
 * color when selected and opens its label beside the icon. A press squishes
 * it to 95% and the selection settles at 110%, both with the same
 * medium-bouncy spring and without a ripple, so the shape's own motion is
 * the whole feedback.
 */
@Composable
private fun FloatingNavItem(
    d: Dest,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val label = stringResource(d.label)
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val pressScale by animateFloatAsState(
        targetValue = if (pressed) 0.95f else 1f,
        animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMediumLow),
        label = "navPressScale",
    )
    val selectionScale by animateFloatAsState(
        targetValue = if (selected) 1.1f else 1f,
        animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMediumLow),
        label = "navSelectionScale",
    )
    val container by animateColorAsState(
        targetValue = if (selected) {
            MaterialTheme.colorScheme.primary
        } else {
            MaterialTheme.colorScheme.surfaceContainerLow
        },
        animationSpec = tween(320, easing = Motion.Emphasized),
        label = "navContainer",
    )
    val content by animateColorAsState(
        targetValue = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
        animationSpec = tween(320, easing = Motion.Emphasized),
        label = "navContent",
    )
    Row(
        modifier = modifier
            .graphicsLayer {
                scaleX = pressScale * selectionScale
                scaleY = pressScale * selectionScale
            }
            .height(48.dp)
            .defaultMinSize(minWidth = 48.dp)
            .clip(RoundedCornerShape(24.dp))
            .background(container)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
    ) {
        Icon(
            painter = painterResource(d.icon),
            contentDescription = label,
            tint = content,
            modifier = Modifier.size(24.dp),
        )
        AnimatedVisibility(
            visible = selected,
            enter = fadeIn(tween(Motion.DurationShort4)) +
                expandHorizontally(
                    animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMedium),
                    expandFrom = Alignment.Start,
                ),
            exit = fadeOut(tween(Motion.DurationShort4)) +
                shrinkHorizontally(
                    animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMedium),
                    shrinkTowards = Alignment.Start,
                ),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = content,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 120.dp),
            )
        }
    }
}
