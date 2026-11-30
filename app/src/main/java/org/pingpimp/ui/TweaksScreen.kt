package org.pingpimp.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SplitButtonDefaults
import androidx.compose.material3.SplitButtonLayout
import androidx.compose.material3.Text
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

/**
 * The tweak preset selector as an M3E split button (matraic.github.io/m3e
 * split-button): the leading button carries the primary action — advancing to
 * the next preset — while the trailing arrow opens the full menu with the
 * active preset checked, uniting both actions on one expressive surface.
 */
@Composable
private fun PresetSplitButton(
    current: Preset,
    enabled: Boolean,
    onPick: (Preset) -> Unit,
    modifier: Modifier = Modifier,
) {
    var menuOpen by remember { mutableStateOf(false) }
    SplitButtonLayout(
        modifier = modifier,
        leadingButton = {
            SplitButtonDefaults.LeadingButton(
                onClick = {
                    // Quick cycle: tapping the leading half advances to the
                    // next preset.
                    val next = Preset.entries[(current.ordinal + 1) % Preset.entries.size]
                    onPick(next)
                },
                enabled = enabled,
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_tune),
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.size(8.dp))
                Text(stringResource(current.label()))
            }
        },
        trailingButton = {
            SplitButtonDefaults.TrailingButton(
                checked = menuOpen,
                onCheckedChange = { menuOpen = it },
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_arrow_drop),
                    contentDescription = stringResource(R.string.tweaks_preset),
                )
            }
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                Preset.entries.forEach { p ->
                    DropdownMenuItem(
                        text = { Text(stringResource(p.label())) },
                        leadingIcon = { Icon(painterResource(R.drawable.ic_star), contentDescription = null) },
                        trailingIcon = {
                            if (p == current) Icon(painterResource(R.drawable.ic_check), contentDescription = null)
                        },
                        onClick = {
                            menuOpen = false
                            onPick(p)
                        },
                    )
                }
            }
        },
    )
}

/**
 * The TCP congestion-control selector as an M3E split button: the leading
 * button is the primary action — jumping back to the kernel default — and
 * the trailing arrow opens the menu of every available algorithm with the
 * active one checked.
 */
@Composable
private fun TcpSplitButton(
    current: String,
    available: List<String>,
    onPick: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var menuOpen by remember { mutableStateOf(false) }
    SplitButtonLayout(
        modifier = modifier,
        leadingButton = {
            SplitButtonDefaults.LeadingButton(onClick = { onPick("") }) {
                Icon(
                    painter = painterResource(R.drawable.ic_bolt),
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.size(8.dp))
                Text(if (current.isEmpty()) stringResource(R.string.tcp_kernel_default) else current)
            }
        },
        trailingButton = {
            SplitButtonDefaults.TrailingButton(
                checked = menuOpen,
                onCheckedChange = { menuOpen = it },
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_arrow_drop),
                    contentDescription = stringResource(R.string.tweaks_tcp),
                )
            }
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.tcp_kernel_default)) },
                    leadingIcon = { Icon(painterResource(R.drawable.ic_tune), contentDescription = null) },
                    trailingIcon = {
                        if (current.isEmpty()) Icon(painterResource(R.drawable.ic_check), contentDescription = null)
                    },
                    onClick = {
                        menuOpen = false
                        onPick("")
                    },
                )
                available.forEach { algo ->
                    DropdownMenuItem(
                        text = { Text(algo) },
                        leadingIcon = { Icon(painterResource(R.drawable.ic_bolt), contentDescription = null) },
                        trailingIcon = {
                            if (current == algo) Icon(painterResource(R.drawable.ic_check), contentDescription = null)
                        },
                        onClick = {
                            menuOpen = false
                            onPick(algo)
                        },
                    )
                }
            }
        },
    )
}

@Composable
fun TweaksScreen(vm: MainViewModel, pad: PaddingValues) {
    val config by vm.config.collectAsState()
    val tcp by vm.availableTcp.collectAsState()
    var dnsTarget by remember { mutableStateOf<DnsTarget?>(null) }

    LazyColumn(contentPadding = contentPadding(pad)) {
        item { SectionHeader(R.string.tweaks_preset) }
        item {
            PresetSplitButton(
                current = config.preset,
                enabled = !config.autoMode,
                onPick = { vm.setPreset(it) },
                modifier = Modifier.padding(horizontal = ScreenMargin),
            )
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
            TcpSplitButton(
                current = config.tcpAlgo,
                available = tcp,
                onPick = { vm.setTcp(it) },
                modifier = Modifier.padding(horizontal = ScreenMargin),
            )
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
