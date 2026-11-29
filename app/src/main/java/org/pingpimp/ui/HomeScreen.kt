package org.pingpimp.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import org.pingpimp.MainViewModel
import org.pingpimp.R
import org.pingpimp.RootState
import org.pingpimp.merge.Engine
import org.pingpimp.tweaks.Profile

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun HomeScreen(vm: MainViewModel, onToggleMerge: () -> Unit, pad: PaddingValues) {
    val root by vm.root.collectAsState()
    val phase by vm.mergePhase.collectAsState()
    val status by vm.status.collectAsState()

    LazyColumn(contentPadding = contentPadding(pad)) {
        item { MergePowerButton(phase, onToggleMerge) }
        item { SectionHeader(R.string.home_status) }
        item {
            val text = when (root) {
                RootState.CHECKING -> R.string.home_root_checking
                RootState.GRANTED -> R.string.home_root_ok
                RootState.MISSING -> R.string.home_root_missing
            }
            ListItem(headlineContent = { Text(stringResource(text)) })
        }
        item {
            if (!status.online) {
                ListItem(headlineContent = { Text(stringResource(R.string.home_offline)) })
            } else {
                ListItem(
                    overlineContent = { Text(stringResource(R.string.home_link) + " · " + status.iface) },
                    headlineContent = {
                        Text(stringResource(R.string.home_score, status.score, status.rttMs, status.lossPct))
                    },
                    supportingContent = status.profile?.let { p ->
                        { Text(stringResource(R.string.home_profile) + ": " + stringResource(p.label())) }
                    },
                )
            }
        }
        status.autoActivity?.let { act ->
            item {
                ListItem(
                    overlineContent = { Text(stringResource(R.string.home_auto)) },
                    headlineContent = { Text(stringResource(act.label())) },
                )
            }
        }
    }
}

@StringRes
private fun Profile.label(): Int = when (this) {
    Profile.WEAK_NETWORK -> R.string.profile_weak
    Profile.LOW_LATENCY -> R.string.profile_low
}

@StringRes
private fun Engine.Phase.label(): Int = when (this) {
    Engine.Phase.OFF -> R.string.merge_off
    Engine.Phase.STARTING -> R.string.merge_starting
    Engine.Phase.ON -> R.string.merge_on
    Engine.Phase.PAUSED -> R.string.merge_paused
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun MergePowerButton(phase: Engine.Phase, onClick: () -> Unit) {
    val active = phase == Engine.Phase.ON || phase == Engine.Phase.PAUSED
    val container = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHighest
    val content = if (active) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant
    val shape = if (active) MaterialShapes.Cookie9Sided.toShape() else MaterialShapes.Circle.toShape()
    androidx.compose.foundation.layout.Column(
        modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Surface(onClick = onClick, shape = shape, color = container, contentColor = content, modifier = Modifier.size(176.dp)) {
            Box(contentAlignment = Alignment.Center) {
                if (phase == Engine.Phase.STARTING) {
                    LoadingIndicator()
                } else {
                    Icon(
                        painterResource(R.drawable.ic_power),
                        contentDescription = stringResource(R.string.home_merge),
                        modifier = Modifier.size(56.dp),
                    )
                }
            }
        }
        Text(stringResource(R.string.home_merge), style = MaterialTheme.typography.titleMedium)
        Text(
            stringResource(phase.label()),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
