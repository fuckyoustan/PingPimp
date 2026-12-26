package org.pingpimp.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import org.pingpimp.MainViewModel
import org.pingpimp.R
import org.pingpimp.tweaks.DnsProviders
import org.pingpimp.tweaks.Ipv6Mode
import org.pingpimp.tweaks.Preset
import org.pingpimp.tweaks.Toggle
import org.pingpimp.tweaks.TweakConfig

@Composable
fun TweaksScreen(vm: MainViewModel, onOpenIpv6Check: () -> Unit, pad: PaddingValues) {
    val config by vm.config.collectAsState()
    val tcp by vm.availableTcp.collectAsState()
    val status by vm.status.collectAsState()
    var dnsTarget by remember { mutableStateOf<DnsTarget?>(null) }

    LaunchedEffect(Unit) { vm.ensureTcpLoaded() }

    LazyColumn(contentPadding = contentPadding(pad)) {
        item {
            Column(Modifier.fillMaxWidth().padding(horizontal = ScreenMargin, vertical = 12.dp)) {
                val label = when {
                    status.failed -> R.string.tweak_failed
                    !status.ready -> R.string.install_magisk_module
                    status.pending -> R.string.tweak_pending
                    !status.active -> R.string.tweak_paused
                    status.skipped -> R.string.tweak_skipped
                    else -> R.string.tweak_active
                }
                Text(stringResource(label), color = MaterialTheme.colorScheme.onSurface)
                if (status.ready && status.offerImport) {
                    androidx.compose.material3.TextButton(onClick = { vm.importPreferences() }, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.tweak_import))
                    }
                }
                if (status.ready && (!status.active || status.failed)) {
                    Button(onClick = { vm.applyNow() }, enabled = !status.pending, modifier = Modifier.padding(top = 8.dp).heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.tweak_apply))
                    }
                }
            }
        }
        if (!status.ready) return@LazyColumn
        // The tab reads top-down as four blocks: Smart Auto first (it governs
        // everything below), then the network trio — preset, TCP, DNS — in one
        // grouped card, then the IPv6 section (a check row that opens the
        // IPv6 check sub-screen, plus the Optimize/Disable picker, its own
        // block instead of tweak rows), then the manual kernel tweaks. While
        // Smart Auto is on it drives the preset and TCP itself, so those two
        // rows are hidden (not just locked) and the card becomes the
        // per-network DNS picker.
        item { SectionHeader(R.string.tweaks_auto) }
        item {
            GroupedCard(
                modifier = Modifier.padding(horizontal = ScreenMargin),
                rows = listOf {
                    SwitchRow(
                        R.string.tweaks_auto,
                        R.string.tweaks_auto_desc,
                        config.autoMode,
                        icon = R.drawable.ic_star,
                        info = R.string.tweaks_auto_info,
                    ) {
                        vm.setAutoMode(it)
                    }
                },
            )
        }

        item { SectionHeader(if (config.autoMode) R.string.tweaks_dns else R.string.tweaks_preset) }
        item {
            val rows = mutableListOf<@Composable () -> Unit>()
            if (!config.autoMode) {
                // Manual mode: the preset and TCP congestion rows are visible
                // and clickable; Smart Auto hides them and takes over.
                rows += {
                    SheetListRow(
                        title = R.string.tweaks_preset,
                        icon = R.drawable.ic_tune,
                        current = config.preset,
                        entries = Preset.entries.map { it to stringResource(it.label()) },
                        onPick = { vm.setPreset(it) },
                        description = R.string.tweaks_preset_desc,
                        info = R.string.tweaks_preset_info,
                    )
                }
                rows += {
                    SheetListRow(
                        title = R.string.tweaks_tcp,
                        icon = R.drawable.ic_bolt,
                        current = config.tcpAlgo,
                        entries = buildList {
                            add("" to stringResource(R.string.tcp_kernel_default))
                            tcp.forEach { algo -> add(algo to algo) }
                        },
                        onPick = { vm.setTcp(it) },
                        description = R.string.tweaks_tcp_desc,
                        info = R.string.tweaks_tcp_info,
                    )
                }
                rows += { DnsRow(R.string.dns_manual, config.dnsManual, R.drawable.ic_globe) { dnsTarget = DnsTarget.MANUAL } }
            } else {
                rows += { DnsRow(R.string.dns_wifi, config.dnsWifi, R.drawable.ic_wifi) { dnsTarget = DnsTarget.WIFI } }
                rows += { DnsRow(R.string.dns_mobile, config.dnsMobile, R.drawable.ic_cell) { dnsTarget = DnsTarget.MOBILE } }
            }
            GroupedCard(modifier = Modifier.padding(horizontal = ScreenMargin), rows = rows)
        }

        // The IPv6 block, between the network trio and the kernel tweaks: the
        // check row first (it opens the IPv6 check sub-screen, the same push
        // Settings uses for About and Home for Support), then the mode picker.
        // It is deliberately NOT part of the tweaks card - the Optimize/Disable
        // pair it replaces had to hide rows from each other, and one picker
        // makes that whole dance unnecessary.
        item { SectionHeader(R.string.tweaks_ipv6) }
        item {
            GroupedCard(
                modifier = Modifier.padding(horizontal = ScreenMargin),
                rows = listOf(
                    {
                        OptionRow(
                            title = R.string.ipv6_check,
                            description = R.string.ipv6_check_desc,
                            icon = R.drawable.ic_globe,
                            onClick = onOpenIpv6Check,
                            trailingContent = { Chevron() },
                        )
                    },
                    {
                        SheetListRow(
                            title = R.string.tweaks_ipv6_options,
                            icon = R.drawable.ic_globe,
                            current = config.ipv6Mode,
                            entries = Ipv6Mode.entries.map { it to stringResource(it.label()) },
                            onPick = { vm.setIpv6Mode(it) },
                            description = R.string.tweaks_ipv6_options_desc,
                            info = R.string.tweaks_ipv6_info,
                        )
                    },
                ),
            )
        }

        item { SectionHeader(R.string.tweaks_toggles) }
        item {
            GroupedCard(
                modifier = Modifier.padding(horizontal = ScreenMargin),
                rows = Toggle.entries.map { t ->
                    { SwitchRow(t.title(), t.description(), config.isOn(t), icon = t.icon(), info = t.info()) { vm.setToggle(t, it) } }
                },
            )
        }
    }

    dnsTarget?.let { target ->
        val currentHost = when (target) {
            DnsTarget.MANUAL -> config.dnsManual
            DnsTarget.WIFI -> config.dnsWifi
            DnsTarget.MOBILE -> config.dnsMobile
        }
        DnsSheet(
            current = currentHost,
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

/* ------------------------------------------------------------ DNS sheet */

@Composable
private fun DnsRow(@StringRes label: Int, host: String, icon: Int, onClick: () -> Unit) {
    GroupedRow(
        leadingContent = { OptionIcon(icon) },
        headlineContent = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = stringResource(label),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                InfoHintButton(
                    title = stringResource(label),
                    text = stringResource(R.string.tweaks_dns_info),
                    modifier = Modifier.padding(start = 6.dp),
                )
            }
        },
        supportingContent = {
            Text(if (host == TweakConfig.DNS_DEFAULT) stringResource(R.string.dns_default) else host)
        },
        trailingContent = { Chevron() },
        onClick = onClick,
    )
}

@Composable
private fun DnsSheet(current: String, onDismiss: () -> Unit, onPick: (String) -> Unit) {
    var query by remember { mutableStateOf("") }
    var custom by remember { mutableStateOf("") }
    val providers = remember(query) {
        // Alphabetical by provider name; the System default row is rendered
        // separately above this list, so it always stays pinned on top.
        DnsProviders.all
            .filter { (id, host) ->
                host.isNotEmpty() && (query.isBlank() || id.contains(query, true) || host.contains(query, true))
            }
            .sortedBy { it.first }
    }
    // VenForce-style sheet: the picker slides away before the choice lands.
    val sheetState = rememberModalBottomSheetState()
    val scope = rememberCoroutineScope()
    val pick: (String) -> Unit = { host ->
        scope.launch {
            sheetState.hide()
            onPick(host)
        }
    }
    // The stadium "filled + no indicator" field the Apps tab search uses, so
    // the sheet's search reads as the same control.
    val roundFieldColors = TextFieldDefaults.colors(
        focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        focusedIndicatorColor = Color.Transparent,
        unfocusedIndicatorColor = Color.Transparent,
        disabledIndicatorColor = Color.Transparent,
    )
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(bottom = 24.dp),
        ) {
            VenSheetHeader(title = stringResource(R.string.tweaks_dns), onClose = { scope.launch { sheetState.hide(); onDismiss() } })
            // Search first — same stadium style as the Apps tab — sitting
            // above the custom-DNS field.
            TextField(
                value = query,
                onValueChange = { query = it },
                singleLine = true,
                shape = RoundedCornerShape(percent = 50),
                colors = roundFieldColors,
                leadingIcon = { Icon(painterResource(R.drawable.ic_search), contentDescription = null) },
                placeholder = { Text(stringResource(R.string.dns_search)) },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 16.dp, top = 4.dp),
            )
            // Custom DNS: the M3E round field with a stadium apply button.
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 16.dp, top = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextField(
                    value = custom,
                    onValueChange = { custom = it.trim() },
                    singleLine = true,
                    shape = RoundedCornerShape(percent = 50),
                    colors = roundFieldColors,
                    placeholder = { Text(stringResource(R.string.dns_custom)) },
                    modifier = Modifier.weight(1f),
                )
                Button(
                    onClick = { pick(custom) },
                    // Strict hostname validation instead of the old contains('.'):
                    // quotes/semicolons/spaces must never reach a root shell.
                    enabled = DnsProviders.isValidHost(custom),
                    shape = RoundedCornerShape(percent = 50),
                    // Same height as the M3 text field beside it, so the apply
                    // button reads as one control with the custom host column.
                    modifier = Modifier.height(56.dp),
                ) {
                    Text(stringResource(R.string.ok))
                }
            }
            val optionRows = mutableListOf<@Composable () -> Unit>()
            optionRows += {
                SheetOptionRow(
                    label = stringResource(R.string.dns_default),
                    selected = current == TweakConfig.DNS_DEFAULT,
                    onClick = { pick(TweakConfig.DNS_DEFAULT) },
                )
            }
            providers.forEach { (id, host) ->
                optionRows += {
                    SheetOptionRow(
                        label = id,
                        supporting = host,
                        selected = current == host,
                        onClick = { pick(host) },
                    )
                }
            }
            // The sheet's option list reads as the same surface-container
            // cards the pages use, separated by the same hairline gaps.
            GroupedCard(
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp),
                container = MaterialTheme.colorScheme.surfaceContainer,
                rows = optionRows,
            )
        }
    }
}
