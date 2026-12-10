package org.pingpimp.ui

import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import org.pingpimp.Ipv6CheckPhase
import org.pingpimp.MainViewModel
import org.pingpimp.R
import org.pingpimp.tweaks.DnsProviders
import org.pingpimp.tweaks.Ipv6CheckResult
import org.pingpimp.tweaks.Ipv6Mode
import org.pingpimp.tweaks.Preset
import org.pingpimp.tweaks.Toggle
import org.pingpimp.tweaks.TweakConfig

@Composable
fun TweaksScreen(vm: MainViewModel, pad: PaddingValues) {
    val config by vm.config.collectAsState()
    val tcp by vm.availableTcp.collectAsState()
    val ipv6Check by vm.ipv6Check.collectAsState()
    var dnsTarget by remember { mutableStateOf<DnsTarget?>(null) }

    LaunchedEffect(Unit) { vm.ensureTcpLoaded() }

    LazyColumn(contentPadding = contentPadding(pad)) {
        // The tab reads top-down as four blocks: Smart Auto first (it governs
        // everything below), then the network trio — preset, TCP, DNS — in one
        // grouped card, then the IPv6 section (diagnostics card + the
        // Optimize/Disable picker, its own block instead of tweak rows), then
        // the manual kernel tweaks. While Smart Auto is on it drives the
        // preset and TCP itself, so those two rows are hidden (not just
        // locked) and the card becomes the per-network DNS picker.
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

        // The IPv6 block, between the network trio and the kernel tweaks:
        // the check card first (so a verdict is one glance away), then the
        // mode picker. It is deliberately NOT part of the tweaks card - the
        // Optimize/Disable pair it replaces had to hide rows from each other,
        // and one picker makes that whole dance unnecessary.
        item { SectionHeader(R.string.tweaks_ipv6) }
        item {
            Ipv6CheckCard(
                phase = ipv6Check.phase,
                result = ipv6Check.result,
                onRun = { vm.runIpv6Check() },
            )
        }
        item {
            GroupedCard(
                modifier = Modifier.padding(horizontal = ScreenMargin),
                rows = listOf {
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

/* ------------------------------------------------------ IPv6 check card */

/**
 * AZenith's standby-charge compatibility check card, in PingPimp's design
 * language: the leading icon swaps while the scan runs, a spinner springs in
 * beside the headline, the status line below the title animates between the
 * idle hint and the verdict, and one full-width button starts the check.
 * The results land in a monospace console that expands in under the button
 * (AZenith's diagnostics console, scaled down to four lines of output).
 */
@Composable
private fun Ipv6CheckCard(phase: Ipv6CheckPhase, result: Ipv6CheckResult?, onRun: () -> Unit) {
    val running = phase == Ipv6CheckPhase.RUNNING
    val lines = if (phase == Ipv6CheckPhase.DONE && result != null) ipv6CheckLines(result) else emptyList()
    Column(
        modifier = Modifier
            .padding(horizontal = ScreenMargin)
            .fillMaxWidth()
            .clip(RoundedCornerShape(28.dp))
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .padding(16.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // The globe trades places with the refresh glyph while the
            // native diagnostic runs - AZenith swaps its scan icon the same
            // way, so "something is being done" is visible without the ring.
            AnimatedContent(targetState = running, label = "ipv6CheckIcon") { busy ->
                OptionIcon(icon = if (busy) R.drawable.ic_refresh else R.drawable.ic_globe)
            }
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(if (running) R.string.ipv6_check_running else R.string.ipv6_check),
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                val verdict = ipv6Verdict(result)
                // Idle: the two-line hint. Done: the verdict, colored by
                // outcome (primary for a working IPv6, error otherwise).
                AnimatedContent(targetState = verdict, label = "ipv6CheckStatus") { v ->
                    Text(
                        text = v?.text ?: stringResource(R.string.ipv6_check_desc),
                        fontSize = 13.sp,
                        lineHeight = 18.sp,
                        color = v?.color ?: MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            AnimatedVisibility(
                visible = running,
                enter = fadeIn() + scaleIn(),
                exit = fadeOut() + scaleOut(),
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(28.dp),
                    strokeWidth = 3.dp,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
        Spacer(modifier = Modifier.height(14.dp))
        Button(
            onClick = onRun,
            enabled = !running,
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Icon(painterResource(R.drawable.ic_search), contentDescription = null)
            Spacer(modifier = Modifier.width(8.dp))
            Text(stringResource(R.string.ipv6_check_run))
        }
        AnimatedVisibility(
            visible = lines.isNotEmpty(),
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut(),
        ) {
            Column(modifier = Modifier.padding(top = 14.dp)) {
                Ipv6CheckConsole(lines)
            }
        }
    }
}

/** The verdict line under the card title, or null while idle/running. */
private data class Ipv6Verdict(val text: String, val color: Color)

@Composable
private fun ipv6Verdict(result: Ipv6CheckResult?): Ipv6Verdict? {
    if (result == null) return null
    // Locals instead of `when` conditions on result.ping/result.kernel: the
    // same bulletproof smart-cast pattern the engine's parsers use.
    val ping = result.ping
    val kernel = result.kernel
    val error = MaterialTheme.colorScheme.error
    val primary = MaterialTheme.colorScheme.primary
    return when {
        ping != null -> Ipv6Verdict(stringResource(R.string.ipv6_check_ready, ping.first), primary)
        kernel == Ipv6CheckResult.Kernel.MISSING -> Ipv6Verdict(stringResource(R.string.ipv6_check_unsupported), error)
        kernel == Ipv6CheckResult.Kernel.NATIVE_FAIL -> Ipv6Verdict(stringResource(R.string.ipv6_check_native_fail), error)
        kernel == Ipv6CheckResult.Kernel.DISABLED -> Ipv6Verdict(stringResource(R.string.ipv6_check_disabled), error)
        else -> Ipv6Verdict(stringResource(R.string.ipv6_check_down), error)
    }
}

/** Status of one console line: a pass, a warning, or a failure. */
private enum class Ipv6LineStatus { OK, WARN, FAIL }

/**
 * The four check.sh sections as console lines, localized here (the native
 * side reports machine-readable facts). A missing kernel or a dead engine
 * stops the list right there, exactly like the script's early exit: the
 * remaining sections cannot say anything beyond it.
 */
@Composable
private fun ipv6CheckLines(result: Ipv6CheckResult): List<Pair<Ipv6LineStatus, String>> {
    val lines = mutableListOf<Pair<Ipv6LineStatus, String>>()
    when (result.kernel) {
        Ipv6CheckResult.Kernel.OK -> lines += Ipv6LineStatus.OK to stringResource(R.string.ipv6_check_kernel_ok)
        Ipv6CheckResult.Kernel.DISABLED -> lines += Ipv6LineStatus.WARN to stringResource(R.string.ipv6_check_kernel_disabled)
        Ipv6CheckResult.Kernel.MISSING -> {
            lines += Ipv6LineStatus.FAIL to stringResource(R.string.ipv6_check_kernel_missing)
            return lines
        }
        Ipv6CheckResult.Kernel.NATIVE_FAIL -> {
            lines += Ipv6LineStatus.FAIL to stringResource(R.string.ipv6_check_native_fail)
            return lines
        }
    }
    if (result.addresses.isEmpty()) {
        lines += Ipv6LineStatus.FAIL to stringResource(R.string.ipv6_check_addr_none)
    } else {
        result.addresses.forEach { (ip, iface) ->
            lines += Ipv6LineStatus.OK to stringResource(R.string.ipv6_check_addr, ip, iface)
        }
    }
    val gateway = result.gateway
    lines += if (gateway != null) {
        Ipv6LineStatus.OK to stringResource(R.string.ipv6_check_gw, gateway)
    } else {
        Ipv6LineStatus.FAIL to stringResource(R.string.ipv6_check_gw_none)
    }
    val ping = result.ping
    lines += if (ping != null) {
        Ipv6LineStatus.OK to stringResource(R.string.ipv6_check_ping, ping.first, ping.second)
    } else {
        Ipv6LineStatus.FAIL to stringResource(R.string.ipv6_check_ping_none)
    }
    return lines
}

@Composable
private fun Ipv6CheckConsole(lines: List<Pair<Ipv6LineStatus, String>>) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        lines.forEach { (status, text) ->
            Row(verticalAlignment = Alignment.Top) {
                val (icon, tint) = when (status) {
                    Ipv6LineStatus.OK -> R.drawable.ic_check to MaterialTheme.colorScheme.primary
                    Ipv6LineStatus.WARN -> R.drawable.ic_info to MaterialTheme.colorScheme.onSurfaceVariant
                    Ipv6LineStatus.FAIL -> R.drawable.ic_close to MaterialTheme.colorScheme.error
                }
                Icon(
                    painter = painterResource(icon),
                    contentDescription = null,
                    tint = tint,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = text,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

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
