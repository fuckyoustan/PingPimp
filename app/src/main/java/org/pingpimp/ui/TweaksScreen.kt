package org.pingpimp.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import org.pingpimp.MainViewModel
import org.pingpimp.R
import org.pingpimp.tweaks.DnsProviders
import org.pingpimp.tweaks.Preset
import org.pingpimp.tweaks.Toggle
import org.pingpimp.tweaks.TweakConfig

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TweaksScreen(vm: MainViewModel, pad: PaddingValues) {
    val config by vm.config.collectAsState()
    val tcp by vm.availableTcp.collectAsState()
    var dnsTarget by remember { mutableStateOf<DnsTarget?>(null) }

    LazyColumn(contentPadding = contentPadding(pad)) {
        item { SectionHeader(R.string.tweaks_preset) }
        item {
            FlowRow(
                modifier = Modifier.padding(horizontal = ScreenMargin),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Preset.entries.forEach { p ->
                    ToggleButton(
                        checked = config.preset == p,
                        onCheckedChange = { if (it) vm.setPreset(p) },
                        enabled = !config.autoMode,
                    ) { Text(stringResource(p.label())) }
                }
            }
        }

        item { SectionHeader(R.string.tweaks_auto) }
        item {
            GroupedCard(
                modifier = Modifier.padding(horizontal = ScreenMargin),
                rows = listOf {
                    SwitchRow(R.string.tweaks_auto, R.string.tweaks_auto_desc, config.autoMode, icon = R.drawable.ic_star) {
                        vm.setAutoMode(it)
                    }
                },
            )
        }

        item { SectionHeader(R.string.tweaks_toggles) }
        item {
            GroupedCard(
                modifier = Modifier.padding(horizontal = ScreenMargin),
                rows = Toggle.entries.map { t ->
                    { SwitchRow(t.title(), t.description(), config.isOn(t), icon = t.icon()) { vm.setToggle(t, it) } }
                },
            )
        }

        item { SectionHeader(R.string.tweaks_tcp) }
        item {
            FlowRow(
                modifier = Modifier.padding(horizontal = ScreenMargin),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilterChip(
                    selected = config.tcpAlgo.isEmpty(),
                    onClick = { vm.setTcp("") },
                    label = { Text(stringResource(R.string.tcp_kernel_default)) },
                )
                tcp.forEach { algo ->
                    FilterChip(
                        selected = config.tcpAlgo == algo,
                        onClick = { vm.setTcp(algo) },
                        label = { Text(algo) },
                    )
                }
            }
        }

        item { SectionHeader(R.string.tweaks_dns) }
        item {
            val rows = mutableListOf<@Composable () -> Unit>()
            if (config.autoMode) {
                rows += { DnsRow(R.string.dns_wifi, config.dnsWifi, R.drawable.ic_wifi) { dnsTarget = DnsTarget.WIFI } }
                rows += { DnsRow(R.string.dns_mobile, config.dnsMobile, R.drawable.ic_cell) { dnsTarget = DnsTarget.MOBILE } }
            } else {
                rows += { DnsRow(R.string.dns_manual, config.dnsManual, R.drawable.ic_globe) { dnsTarget = DnsTarget.MANUAL } }
            }
            GroupedCard(modifier = Modifier.padding(horizontal = ScreenMargin), rows = rows)
        }
    }

    dnsTarget?.let { target ->
        DnsSheet(
            onDismiss = { dnsTarget = null },
            onPick = { host ->
                when (target) {
                    DnsTarget.MANUAL -> vm.setDns(manual = host)
                    DnsTarget.WIFI -> vm.setDns(wifi = host)
                    DnsTarget.MOBILE -> vm.setDns(mobile = host)
                }
                dnsTarget = null
            },
        )
    }
}

private enum class DnsTarget { MANUAL, WIFI, MOBILE }

@Composable
private fun DnsRow(@StringRes label: Int, host: String, icon: Int, onClick: () -> Unit) {
    GroupedRow(
        leadingContent = { OptionIcon(icon) },
        headlineContent = { Text(stringResource(label)) },
        supportingContent = {
            Text(if (host == TweakConfig.DNS_DEFAULT) stringResource(R.string.dns_default) else host)
        },
        trailingContent = { Chevron() },
        onClick = onClick,
    )
}

@Composable
private fun DnsSheet(onDismiss: () -> Unit, onPick: (String) -> Unit) {
    var query by remember { mutableStateOf("") }
    var custom by remember { mutableStateOf("") }
    val providers = remember(query) {
        DnsProviders.all.filter { (id, host) ->
            host.isNotEmpty() && (query.isBlank() || id.contains(query, true) || host.contains(query, true))
        }
    }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(bottom = 24.dp),
        ) {
            Text(
                text = stringResource(R.string.tweaks_dns),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.padding(start = 24.dp, end = 24.dp, bottom = 12.dp),
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = custom,
                    onValueChange = { custom = it.trim() },
                    label = { Text(stringResource(R.string.dns_custom)) },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                Button(onClick = { onPick(custom) }, enabled = custom.contains('.')) {
                    Text(stringResource(R.string.ok))
                }
            }
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                label = { Text(stringResource(R.string.dns_search)) },
                singleLine = true,
                leadingIcon = { Icon(painterResource(R.drawable.ic_search), contentDescription = null) },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            )
            GroupedCard(
                modifier = Modifier.padding(horizontal = 16.dp),
                rows = buildList {
                    add {
                        GroupedRow(
                            headlineContent = { Text(stringResource(R.string.dns_default)) },
                            onClick = { onPick(TweakConfig.DNS_DEFAULT) },
                        )
                    }
                    providers.forEach { (id, host) ->
                        add {
                            GroupedRow(
                                headlineContent = { Text(id) },
                                supportingContent = { Text(host) },
                                onClick = { onPick(host) },
                            )
                        }
                    }
                },
            )
        }
    }
}
