package org.pingpimp.ui

import androidx.annotation.StringRes
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import org.pingpimp.MainViewModel
import org.pingpimp.R
import org.pingpimp.RootState
import org.pingpimp.merge.Engine
import org.pingpimp.tweaks.Preset
import org.pingpimp.tweaks.Profile

@Composable
fun HomeScreen(vm: MainViewModel, onToggleMerge: () -> Unit, pad: PaddingValues) {
    val root by vm.root.collectAsState()
    val phase by vm.mergePhase.collectAsState()
    val status by vm.status.collectAsState()

    LazyColumn(contentPadding = contentPadding(pad)) {
        item { MergePowerButton(phase, onToggleMerge) }
        item { SectionHeader(R.string.home_status) }
        if (status.online) {
            item { StatCard(status.score, status.rttMs, status.lossPct) }
        }
        item { StatusGroup(root, status.online, status.iface, status.profile, status.autoActivity) }
    }
}

@Composable
private fun StatCard(score: Int, rttMs: Int, lossPct: Int) {
    Surface(
        shape = RoundedCornerShape(28.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = ScreenMargin),
    ) {
        Row(
            modifier = Modifier.padding(vertical = 20.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
        ) {
            Stat(stringResource(R.string.home_stat_score), score.toString())
            Stat(stringResource(R.string.home_stat_rtt), stringResource(R.string.home_stat_unit_ms, rttMs))
            Stat(stringResource(R.string.home_stat_loss), stringResource(R.string.home_stat_loss_value, lossPct))
        }
    }
}

@Composable
private fun Stat(label: String, value: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = value,
            style = MaterialTheme.typography.headlineMedium,
            color = MaterialTheme.colorScheme.primary,
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun StatusGroup(
    root: RootState,
    online: Boolean,
    iface: String,
    profile: Profile?,
    autoActivity: Preset?,
) {
    val rows = mutableListOf<@Composable () -> Unit>()
    rows += {
        val tint = when (root) {
            RootState.CHECKING -> MaterialTheme.colorScheme.onSurfaceVariant
            RootState.GRANTED -> MaterialTheme.colorScheme.primary
            RootState.MISSING -> MaterialTheme.colorScheme.error
        }
        val text = when (root) {
            RootState.CHECKING -> R.string.home_root_checking
            RootState.GRANTED -> R.string.home_root_ok
            RootState.MISSING -> R.string.home_root_missing
        }
        GroupedRow(
            leadingContent = { TonalIcon(R.drawable.ic_power, content = tint) },
            headlineContent = { Text(stringResource(text)) },
        )
    }
    rows += {
        GroupedRow(
            leadingContent = { TonalIcon(if (online) R.drawable.ic_wifi else R.drawable.ic_cell) },
            headlineContent = { Text(stringResource(if (online) R.string.home_link else R.string.home_offline)) },
            supportingContent = if (online) {
                { Text(iface.ifBlank { "—" }) }
            } else {
                null
            },
        )
    }
    profile?.let { p ->
        rows += {
            GroupedRow(
                leadingContent = { TonalIcon(R.drawable.ic_tune) },
                headlineContent = { Text(stringResource(R.string.home_profile)) },
                supportingContent = { Text(stringResource(p.label())) },
            )
        }
    }
    autoActivity?.let { act ->
        rows += {
            GroupedRow(
                leadingContent = {
                    TonalIcon(
                        R.drawable.ic_apps,
                        container = MaterialTheme.colorScheme.tertiaryContainer,
                        content = MaterialTheme.colorScheme.onTertiaryContainer,
                    )
                },
                headlineContent = { Text(stringResource(R.string.home_auto)) },
                supportingContent = { Text(stringResource(act.label())) },
            )
        }
    }
    GroupedCard(
        modifier = Modifier.padding(top = 8.dp, start = ScreenMargin, end = ScreenMargin),
        rows = rows,
    )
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

@Composable
private fun MergePowerButton(phase: Engine.Phase, onClick: () -> Unit) {
    val active = phase == Engine.Phase.ON || phase == Engine.Phase.PAUSED
    val container = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHighest
    val content = if (active) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant
    val shape = if (active) MaterialShapes.Cookie9Sided.toShape() else MaterialShapes.Circle.toShape()
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    // The button settles back with a spring, so a tap feels physical instead
    // of snapping back to rest.
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.92f else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMediumLow,
        ),
        label = "powerScale",
    )
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Surface(
            onClick = onClick,
            interactionSource = interaction,
            shape = shape,
            color = container,
            contentColor = content,
            modifier = Modifier
                .size(176.dp)
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                },
        ) {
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
        PhasePill(phase)
    }
}

@Composable
private fun PhasePill(phase: Engine.Phase) {
    val (container, content) = when (phase) {
        Engine.Phase.ON -> MaterialTheme.colorScheme.primaryContainer to MaterialTheme.colorScheme.onPrimaryContainer
        Engine.Phase.STARTING -> MaterialTheme.colorScheme.secondaryContainer to MaterialTheme.colorScheme.onSecondaryContainer
        Engine.Phase.PAUSED -> MaterialTheme.colorScheme.tertiaryContainer to MaterialTheme.colorScheme.onTertiaryContainer
        Engine.Phase.OFF -> MaterialTheme.colorScheme.surfaceContainerHighest to MaterialTheme.colorScheme.onSurfaceVariant
    }
    Surface(shape = RoundedCornerShape(50), color = container, contentColor = content) {
        Text(
            text = stringResource(phase.label()),
            style = MaterialTheme.typography.labelLarge,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
        )
    }
}
