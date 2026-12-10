package org.pingpimp.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.pingpimp.Ipv6CheckPhase
import org.pingpimp.MainViewModel
import org.pingpimp.R
import org.pingpimp.tweaks.Ipv6CheckResult

/**
 * The IPv6 check sub-screen, opened from the Tweaks tab the same way Settings
 * opens About and Home opens Support: one row in the IPv6 card pushes this
 * window over the whole screen. It carries what used to sit inline on the
 * tab — the AZenith-style diagnostics card (the leading icon swaps while the
 * native scan runs, a spinner springs in beside the headline, the status
 * line animates between the idle hint and the verdict, one full-width button
 * starts the check) — plus the check.sh sections as result rows below it,
 * which a tab could never afford. The last finished result stays on screen
 * while a re-run is in flight, the way AZenith's diagnostics console keeps
 * its history readable during a scan.
 */
@Composable
fun Ipv6CheckScreen(vm: MainViewModel, onBack: () -> Unit) {
    val state by vm.ipv6Check.collectAsState()
    // A local snapshot: `state` is a delegated property, so smart casts on
    // `state.result` would not hold; the engine parsers use the same pattern.
    val result = state.result
    SubScreenScaffold(
        title = stringResource(R.string.ipv6_check),
        onBack = onBack,
    ) { pad ->
        LazyColumn(contentPadding = contentPadding(pad)) {
            item {
                Ipv6DiagnosticsCard(
                    phase = state.phase,
                    result = result,
                    onRun = { vm.runIpv6Check() },
                )
            }
            // Only a finished run has lines; IDLE shows the card alone and
            // RUNNING keeps the previous verdict under the button, exactly
            // like the console AZenith leaves on screen mid-scan.
            if (result != null) {
                item { Ipv6ResultCard(result) }
            }
        }
    }
}

/* ------------------------------------------------------ Diagnostics card */

/**
 * AZenith's standby-charge compatibility check card, in PingPimp's design
 * language: the leading icon swaps while the scan runs, a spinner springs in
 * beside the headline, the status line below the title animates between the
 * idle hint and the verdict, and one full-width button starts the check.
 */
@Composable
private fun Ipv6DiagnosticsCard(phase: Ipv6CheckPhase, result: Ipv6CheckResult?, onRun: () -> Unit) {
    val running = phase == Ipv6CheckPhase.RUNNING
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
    }
}

/* --------------------------------------------------------- Result rows */

/**
 * The four check.sh sections as grouped rows: one line per kernel, address,
 * gateway and reachability fact, each with its own pass/warn/fail glyph in
 * the leading slot — AZenith's node list, applied to diagnostics.
 */
@Composable
private fun Ipv6ResultCard(result: Ipv6CheckResult) {
    val lines = ipv6CheckLines(result)
    GroupedCard(
        modifier = Modifier.padding(top = CardGap, start = ScreenMargin, end = ScreenMargin),
        rows = lines.map { (status, text) ->
            { Ipv6CheckRow(status, text) }
        },
    )
}

@Composable
private fun Ipv6CheckRow(status: Ipv6LineStatus, text: String) {
    val (icon, tint) = when (status) {
        Ipv6LineStatus.OK -> R.drawable.ic_check to MaterialTheme.colorScheme.primary
        Ipv6LineStatus.WARN -> R.drawable.ic_info to MaterialTheme.colorScheme.onSurfaceVariant
        Ipv6LineStatus.FAIL -> R.drawable.ic_close to MaterialTheme.colorScheme.error
    }
    GroupedRow(
        leadingContent = { OptionIcon(icon = icon, tint = tint) },
        headlineContent = {
            Text(
                text = text,
                fontSize = 14.sp,
                lineHeight = 19.sp,
                color = MaterialTheme.colorScheme.onSurface,
            )
        },
    )
}

/* ------------------------------------------------------------- Verdict */

/** The verdict line under the card title, or null while idle/running. */
private data class Ipv6Verdict(val text: String, val color: androidx.compose.ui.graphics.Color)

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

/** Status of one result line: a pass, a warning, or a failure. */
private enum class Ipv6LineStatus { OK, WARN, FAIL }

/**
 * The four check.sh sections as localized lines (the native side reports
 * machine-readable facts). A missing kernel or a dead engine stops the list
 * right there, exactly like the script's early exit: the remaining sections
 * cannot say anything beyond it.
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
