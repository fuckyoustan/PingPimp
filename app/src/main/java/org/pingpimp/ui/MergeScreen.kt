package org.pingpimp.ui

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import java.util.Locale
import org.pingpimp.MainViewModel
import org.pingpimp.R
import org.pingpimp.merge.Stats

private fun mbit(bytesPerSec: Double) = String.format(Locale.US, "%.1f", bytesPerSec * 8 / 1_000_000)

/** Icon that matches a network interface name. */
private fun netIcon(name: String): Int = when {
    name.contains("wifi", true) || name.contains("wlan", true) -> R.drawable.ic_wifi
    name.contains("rmnet", true) || name.contains("ccmni", true) ||
        name.contains("cell", true) || name.contains("data", true) -> R.drawable.ic_cell
    else -> R.drawable.ic_ethernet
}

@Composable
fun MergeScreen(vm: MainViewModel, pad: PaddingValues) {
    val stats by vm.mergeStats.collectAsState()
    val even by vm.evenSplit.collectAsState()
    val all by vm.useAllNetworks.collectAsState()
    val pause by vm.autoPause.collectAsState()
    val boot by vm.startOnBoot.collectAsState()
    var editing by remember { mutableStateOf<Stats?>(null) }

    LazyColumn(contentPadding = contentPadding(pad)) {
        item { SectionHeader(R.string.merge_networks) }
        item {
            GroupedCard(
                modifier = Modifier.padding(horizontal = ScreenMargin),
                rows = if (stats.isEmpty()) {
                    listOf({ NetworkRow(name = null, status = null, rateIn = 0.0, rateOut = 0.0, limit = 0.0, onClick = null) })
                } else {
                    stats.map { s ->
                        {
                            NetworkRow(
                                name = s.name,
                                status = s.status,
                                rateIn = s.rateIn,
                                rateOut = s.rateOut,
                                limit = s.limitMbps,
                                onClick = { editing = s },
                            )
                        }
                    }
                },
            )
        }

        item { SectionHeader(R.string.merge_options) }
        item {
            GroupedCard(
                modifier = Modifier.padding(horizontal = ScreenMargin),
                rows = listOf(
                    { SwitchRow(R.string.merge_even_split, R.string.merge_even_split_desc, even) { vm.setEvenSplit(it) } },
                    { SwitchRow(R.string.merge_use_all, R.string.merge_use_all_desc, all) { vm.setUseAllNetworks(it) } },
                    { SwitchRow(R.string.merge_auto_pause, R.string.merge_auto_pause_desc, pause) { vm.setAutoPause(it) } },
                    { SwitchRow(R.string.merge_boot, R.string.merge_boot_desc, boot) { vm.setStartOnBoot(it) } },
                ),
            )
        }
        item {
            Text(
                text = stringResource(R.string.merge_vpn_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 12.dp),
            )
        }
    }

    editing?.let { s ->
        var text by remember(s.name) { mutableStateOf(if (s.limitMbps > 0) s.limitMbps.toString() else "") }
        AlertDialog(
            onDismissRequest = { editing = null },
            title = { Text(stringResource(R.string.merge_limit, s.name)) },
            text = {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    label = { Text(stringResource(R.string.merge_limit_unit)) },
                    singleLine = true,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    vm.setLimit(s.name, text.toDoubleOrNull() ?: 0.0)
                    editing = null
                }) { Text(stringResource(R.string.ok)) }
            },
            dismissButton = { TextButton(onClick = { editing = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

@Composable
private fun NetworkRow(
    name: String?,
    status: String?,
    rateIn: Double,
    rateOut: Double,
    limit: Double,
    onClick: (() -> Unit)?,
) {
    if (name == null) {
        GroupedRow(headlineContent = { Text(stringResource(R.string.merge_none)) })
        return
    }
    GroupedRow(
        leadingContent = { TonalIcon(netIcon(name)) },
        headlineContent = { Text(name) },
        supportingContent = {
            Text("${status ?: ""} · ↓ ${mbit(rateIn)} ↑ ${mbit(rateOut)} Mbit/s")
        },
        trailingContent = {
            Text(
                text = if (limit > 0) Stats.limitText(limit) else stringResource(R.string.merge_no_limit),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
            )
        },
        onClick = onClick,
    )
}
