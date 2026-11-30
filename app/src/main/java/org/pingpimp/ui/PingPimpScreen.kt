package org.pingpimp.ui

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.material3.Icon
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ShortNavigationBar
import androidx.compose.material3.ShortNavigationBarItem
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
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
    val scroll = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Scaffold(
        modifier = Modifier.nestedScroll(scroll.nestedScrollConnection),
        topBar = {
            LargeFlexibleTopAppBar(
                // The WebUI header keeps the app name on the home tab.
                title = { Text(stringResource(if (dest == Dest.HOME) R.string.app_name else dest.label)) },
                scrollBehavior = scroll,
            )
        },
        bottomBar = {
            ShortNavigationBar {
                Dest.entries.forEach { d ->
                    ShortNavigationBarItem(
                        selected = d == dest,
                        onClick = { dest = d },
                        icon = { Icon(painterResource(d.icon), contentDescription = null) },
                        label = { Text(stringResource(d.label)) },
                    )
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
