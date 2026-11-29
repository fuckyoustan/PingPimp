package org.pingpimp.ui

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ListItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.foundation.clickable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import java.util.Locale
import org.pingpimp.MainViewModel
import org.pingpimp.R
import org.pingpimp.merge.Stats

private fun mbit(bytesPerSec: Double) = String.format(Locale.US, "%.1f", bytesPerSec * 8 / 1_000_000)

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
        if (stats.isEmpty()) {
            item { ListItem(headlineContent = { Text(stringResource(R.string.merge_none)) }) }
        }
        items(stats, key = { it.name }) { s ->
            ListItem(
                headlineContent = { Text(s.name) },
                supportingContent = {
                    Text("${s.status} · ↓ ${mbit(s.rateIn)} ↑ ${mbit(s.rateOut)} Mbit/s")
                },
                trailingContent = {
                    Text(if (s.limitMbps > 0) "${s.limitMbps} Mbit/s" else stringResource(R.string.merge_no_limit))
                },
                modifier = Modifier.clickable { editing = s },
            )
        }

        item { SectionHeader(R.string.merge_options) }
        item { SwitchRow(R.string.merge_even_split, R.string.merge_even_split_desc, even) { vm.setEvenSplit(it) } }
        item { SwitchRow(R.string.merge_use_all, R.string.merge_use_all_desc, all) { vm.setUseAllNetworks(it) } }
        item { SwitchRow(R.string.merge_auto_pause, R.string.merge_auto_pause_desc, pause) { vm.setAutoPause(it) } }
        item { SwitchRow(R.string.merge_boot, R.string.merge_boot_desc, boot) { vm.setStartOnBoot(it) } }
        item { ListItem(supportingContent = { Text(stringResource(R.string.merge_vpn_note)) }, headlineContent = {}) }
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
