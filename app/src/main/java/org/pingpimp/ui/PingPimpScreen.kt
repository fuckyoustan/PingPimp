package org.pingpimp.ui

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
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

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun PingPimpScreen(vm: MainViewModel, onToggleMerge: () -> Unit) {
    var dest by rememberSaveable { mutableStateOf(Dest.HOME) }
    val scroll = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Scaffold(
        modifier = Modifier.nestedScroll(scroll.nestedScrollConnection),
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text(stringResource(dest.label)) },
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
        when (dest) {
            Dest.HOME -> HomeScreen(vm, onToggleMerge, pad)
            Dest.TWEAKS -> TweaksScreen(vm, pad)
            Dest.MERGE -> MergeScreen(vm, pad)
            Dest.APPS -> AppsScreen(vm, pad)
            Dest.SETTINGS -> SettingsScreen(vm, pad)
        }
    }
}
