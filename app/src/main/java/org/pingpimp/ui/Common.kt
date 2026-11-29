package org.pingpimp.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import org.pingpimp.R
import org.pingpimp.tweaks.Preset
import org.pingpimp.tweaks.Toggle

@Composable
fun SectionHeader(@StringRes title: Int) {
    Text(
        text = stringResource(title),
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 24.dp, bottom = 4.dp),
    )
}

@Composable
fun SwitchRow(
    @StringRes title: Int,
    @StringRes description: Int?,
    checked: Boolean,
    enabled: Boolean = true,
    onChange: (Boolean) -> Unit,
) {
    ListItem(
        headlineContent = { Text(stringResource(title)) },
        supportingContent = description?.let { { Text(stringResource(it)) } },
        trailingContent = { Switch(checked = checked, onCheckedChange = null, enabled = enabled) },
        modifier = Modifier.toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onChange),
    )
}

fun contentPadding(pad: PaddingValues): PaddingValues =
    PaddingValues(top = pad.calculateTopPadding(), bottom = pad.calculateBottomPadding() + 16.dp)

@StringRes
fun Preset.label(): Int = when (this) {
    Preset.DEFAULT -> R.string.preset_default
    Preset.GAME -> R.string.preset_game
    Preset.DOWNLOAD -> R.string.preset_download
    Preset.STREAMING -> R.string.preset_streaming
    Preset.SOCIAL -> R.string.preset_social
    Preset.BROWSING -> R.string.preset_browsing
    Preset.OUTDOOR -> R.string.preset_outdoor
}

@StringRes
fun Toggle.title(): Int = when (this) {
    Toggle.NET_STATE -> R.string.t_net_state
    Toggle.DATA_SAVER -> R.string.t_saver
    Toggle.IPV6_OFF -> R.string.t_ipv6
    Toggle.NIC_OFFLOAD_OFF -> R.string.t_nic
    Toggle.IRQ_AFFINITY -> R.string.t_irq
    Toggle.KSOFT_BOOST -> R.string.t_ksoft
    Toggle.WIFI_LOW_JITTER -> R.string.t_wifips
    Toggle.CONNTRACK -> R.string.t_conntrack
    Toggle.TRAFFIC_CONTROL -> R.string.t_tc
}

@StringRes
fun Toggle.description(): Int = when (this) {
    Toggle.NET_STATE -> R.string.d_net_state
    Toggle.DATA_SAVER -> R.string.d_saver
    Toggle.IPV6_OFF -> R.string.d_ipv6
    Toggle.NIC_OFFLOAD_OFF -> R.string.d_nic
    Toggle.IRQ_AFFINITY -> R.string.d_irq
    Toggle.KSOFT_BOOST -> R.string.d_ksoft
    Toggle.WIFI_LOW_JITTER -> R.string.d_wifips
    Toggle.CONNTRACK -> R.string.d_conntrack
    Toggle.TRAFFIC_CONTROL -> R.string.d_tc
}
