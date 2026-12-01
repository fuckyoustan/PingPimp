package org.pingpimp.ui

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
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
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

@Composable
fun PingPimpScreen(vm: MainViewModel, onToggleMerge: () -> Unit) {
    var dest by rememberSaveable { mutableStateOf(Dest.HOME) }
    val config by vm.config.collectAsState()
    val scroll = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()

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

    Scaffold(
        modifier = Modifier
            .nestedScroll(scroll.nestedScrollConnection)
            .then(if (config.floatingNav) Modifier.nestedScroll(navScrollConnection) else Modifier),
        topBar = {
            LargeFlexibleTopAppBar(
                // The WebUI header keeps the app name on the home tab.
                title = { Text(stringResource(if (dest == Dest.HOME) R.string.app_name else dest.label)) },
                scrollBehavior = scroll,
            )
        },
        bottomBar = {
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
        },
    ) { pad ->
        // Screen changes follow AZenith's push/pop language (upstream
        // Transitions.kt): the arriving tab enters from half the width and
        // scales up from 0.92 while the leaving one recedes a quarter of the
        // width (parallax); going back mirrors it. 450ms, AZenith's heavier
        // decelerate curve for entries and the shared accelerate curve for
        // exits.
        AnimatedContent(
            targetState = dest,
            modifier = Modifier,
            transitionSpec = {
                val forward = initialState.ordinal < targetState.ordinal
                val enter = slideInHorizontally(
                    animationSpec = tween(Motion.ZenithTransition, easing = Motion.ZenithDecelerate),
                    initialOffsetX = { if (forward) it / 2 else -it / 4 },
                ) + scaleIn(
                    animationSpec = tween(Motion.ZenithTransition, easing = Motion.ZenithDecelerate),
                    initialScale = if (forward) 0.92f else 0.95f,
                ) + fadeIn(
                    animationSpec = tween(
                        Motion.ZenithTransition / 2,
                        easing = if (forward) Motion.EmphasizedAccelerate else Motion.ZenithDecelerate,
                    ),
                )
                val exitSlide = slideOutHorizontally(
                    animationSpec = tween(Motion.ZenithTransition, easing = Motion.EmphasizedAccelerate),
                    targetOffsetX = { if (forward) -it / 4 else it / 2 },
                )
                val exit = if (forward) {
                    exitSlide + fadeOut(
                        animationSpec = tween(Motion.ZenithTransition / 2, easing = Motion.EmphasizedAccelerate),
                    )
                } else {
                    exitSlide + scaleOut(
                        animationSpec = tween(Motion.ZenithTransition, easing = Motion.EmphasizedAccelerate),
                        targetScale = 0.92f,
                    ) + fadeOut(
                        animationSpec = tween(Motion.ZenithTransition / 2, easing = Motion.EmphasizedAccelerate),
                    )
                }
                (enter togetherWith exit).using(SizeTransform(clip = false))
            },
            label = "screen",
        ) { d ->
            when (d) {
                Dest.HOME -> HomeScreen(vm, onRecheckRoot = { vm.recheckRoot() }, pad)
                Dest.TWEAKS -> TweaksScreen(vm, pad)
                Dest.MERGE -> MergeScreen(vm, onToggleMerge, pad)
                Dest.APPS -> AppsScreen(vm, pad)
                Dest.SETTINGS -> SettingsScreen(vm, pad)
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
