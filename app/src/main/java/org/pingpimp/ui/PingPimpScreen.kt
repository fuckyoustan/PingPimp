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
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
        // Screens slide a fifth of the window height with the MD3 emphasized
        // curves: decelerate for the arriving screen, accelerate for the one
        // leaving, so the switch reads as one continuous movement.
        AnimatedContent(
            targetState = dest,
            modifier = Modifier,
            transitionSpec = {
                val forward = initialState.ordinal < targetState.ordinal
                val enter = fadeIn(
                    animationSpec = tween(Motion.DurationMedium2, easing = Motion.EmphasizedDecelerate),
                ) + slideInVertically(
                    animationSpec = tween(Motion.DurationMedium3, easing = Motion.EmphasizedDecelerate),
                ) { full -> if (forward) full / 20 else -full / 20 }
                val exit = fadeOut(
                    animationSpec = tween(Motion.DurationShort4, easing = Motion.EmphasizedAccelerate),
                ) + slideOutVertically(
                    animationSpec = tween(Motion.DurationShort4, easing = Motion.EmphasizedAccelerate),
                ) { full -> if (forward) -full / 24 else full / 24 }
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
 * The floating navigation bar, brought to the M3E spec: a 64dp stadium
 * container on `surfaceContainer` with level-1 elevation and 48dp touch
 * targets, whose active item is a pill in the secondary container color —
 * the same active-indicator treatment as the fixed [BottomNav], so the two
 * nav modes read as one component. It tucks below the window while the user
 * scrolls down and returns on the next upward scroll.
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
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .graphicsLayer {
                translationY = tuck * (size.height + 40.dp.toPx())
            },
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            shape = RoundedCornerShape(percent = 50),
            color = MaterialTheme.colorScheme.surfaceContainer,
            shadowElevation = 3.dp,
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 600.dp),
        ) {
            Row(
                modifier = Modifier.padding(8.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Dest.entries.forEach { d ->
                    FloatingNavItem(
                        d = d,
                        selected = d == dest,
                        onClick = { onDest(d) },
                        // The active pill flexes into leftover space like the
                        // WebUI flex-basis rule; inactive slots stay fixed.
                        modifier = if (d == dest) Modifier.weight(1f, fill = false) else Modifier,
                    )
                }
            }
        }
    }
}

/**
 * One destination slot inside the floating bar. The M3E button vocabulary:
 * the pill is round at rest and morphs toward a square with a spring while
 * pressed, the active state crossfades into the secondary container, and
 * the label of the active destination opens up next to the icon.
 */
@Composable
private fun RowScope.FloatingNavItem(
    d: Dest,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val label = stringResource(d.label)
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val corner by animateFloatAsState(
        targetValue = if (pressed) 36f else 50f,
        animationSpec = spring(dampingRatio = Spring.DampingRatioLowBouncy, stiffness = Spring.StiffnessMedium),
        label = "navCorner",
    )
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.9f else 1f,
        animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMedium),
        label = "navItemScale",
    )
    val container by animateColorAsState(
        targetValue = if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent,
        animationSpec = tween(Motion.DurationMedium2, easing = Motion.Emphasized),
        label = "navContainer",
    )
    val content by animateColorAsState(
        targetValue = if (selected) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
        animationSpec = tween(Motion.DurationMedium2, easing = Motion.Emphasized),
        label = "navContent",
    )
    Row(
        modifier = modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .height(48.dp)
            .clip(RoundedCornerShape(percent = corner.toInt()))
            .background(container)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(horizontal = if (selected) 16.dp else 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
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
                expandHorizontally(spring(dampingRatio = Spring.DampingRatioLowBouncy, stiffness = Spring.StiffnessMedium)),
            exit = fadeOut(tween(Motion.DurationShort4)) +
                shrinkHorizontally(spring(dampingRatio = Spring.DampingRatioLowBouncy, stiffness = Spring.StiffnessMedium)),
        ) {
            Text(
                text = label,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = content,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 108.dp),
            )
        }
    }
}
