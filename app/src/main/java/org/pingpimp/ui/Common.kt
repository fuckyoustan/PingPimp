package org.pingpimp.ui

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import org.pingpimp.R
import org.pingpimp.tweaks.Preset
import org.pingpimp.tweaks.Toggle

/**
 * MD3 motion tokens. `material3.tokens.MotionTokens` is internal, so the
 * spec's emphasized curves and durations are written out here.
 */
object Motion {
    /** Elements arriving: fast start, gentle settle. */
    val EmphasizedDecelerate = androidx.compose.animation.core.CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f)

    /** Elements departing: slow start, quick exit. */
    val EmphasizedAccelerate = androidx.compose.animation.core.CubicBezierEasing(0.3f, 0f, 0.8f, 0.15f)

    /** The default for most M3 transitions. */
    val Emphasized = androidx.compose.animation.core.CubicBezierEasing(0.2f, 0f, 0f, 1f)

    const val DurationShort4 = 200
    const val DurationMedium2 = 300
    const val DurationMedium3 = 350
}

/** Screen margin used by grouped cards and chip rows. */
val ScreenMargin = 16.dp

/**
 * Corner shape of row [index] inside a group of [count] rows: the first row
 * rounds its top corners, the last row its bottom corners, a single row all
 * of them. The outer radius follows the M3 expressive extra-large token.
 */
fun groupRowShape(index: Int, count: Int): Shape {
    val outer = 28.dp
    val inner = 4.dp
    return when {
        count <= 1 -> RoundedCornerShape(outer)
        index == 0 && index == count - 1 -> RoundedCornerShape(outer)
        index == 0 -> RoundedCornerShape(topStart = outer, topEnd = outer, bottomStart = inner, bottomEnd = inner)
        index == count - 1 -> RoundedCornerShape(topStart = inner, topEnd = inner, bottomStart = outer, bottomEnd = outer)
        else -> RoundedCornerShape(inner)
    }
}

/**
 * A grouped list container: rows sit on `surfaceContainerLow` and share one
 * rounded silhouette, the way Android system settings group related rows.
 */
@Composable
fun GroupedCard(
    rows: List<@Composable () -> Unit>,
    modifier: Modifier = Modifier,
) {
    if (rows.isEmpty()) return
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        rows.forEachIndexed { index, row ->
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(groupRowShape(index, rows.size))
                    .background(MaterialTheme.colorScheme.surfaceContainerLow),
            ) {
                row()
            }
        }
    }
}

/**
 * One row inside a [GroupedCard]: leading content, headline, supporting text
 * and trailing content on the tonal group surface.
 */
@Composable
fun GroupedRow(
    headlineContent: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    supportingContent: (@Composable () -> Unit)? = null,
    leadingContent: (@Composable () -> Unit)? = null,
    trailingContent: (@Composable () -> Unit)? = null,
    onClick: (() -> Unit)? = null,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        leadingContent?.invoke()
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(start = if (leadingContent != null) 16.dp else 0.dp),
        ) {
            ProvideTextStyle(value = MaterialTheme.typography.bodyLarge) {
                CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
                    headlineContent()
                }
            }
            supportingContent?.let {
                CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurfaceVariant) {
                    ProvideTextStyle(value = MaterialTheme.typography.bodyMedium) { it() }
                }
            }
        }
        trailingContent?.let {
            Box(modifier = Modifier.padding(start = 16.dp), contentAlignment = Alignment.Center) { it() }
        }
    }
}

/** A whole-row switch setting inside a [GroupedCard]. */
@Composable
fun SwitchRow(
    @StringRes title: Int,
    @StringRes description: Int?,
    checked: Boolean,
    enabled: Boolean = true,
    onChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = onChange,
            )
            .padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = stringResource(title),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
            description?.let {
                Text(
                    text = stringResource(it),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Switch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}

/** A leading icon inside a tonal circular container. */
@Composable
fun TonalIcon(
    @DrawableRes icon: Int,
    modifier: Modifier = Modifier,
    container: Color = MaterialTheme.colorScheme.secondaryContainer,
    content: Color = MaterialTheme.colorScheme.onSecondaryContainer,
    iconSize: Int = 22,
) {
    Box(
        modifier = modifier
            .size(40.dp)
            .background(container, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painter = painterResource(icon),
            contentDescription = null,
            tint = content,
            modifier = Modifier.size(iconSize.dp),
        )
    }
}

/** Section label above groups and chip rows. */
@Composable
fun SectionHeader(@StringRes title: Int) {
    Text(
        text = stringResource(title),
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(
            start = ScreenMargin + 4.dp,
            end = ScreenMargin + 4.dp,
            top = 24.dp,
            bottom = 8.dp,
        ),
    )
}

/** Small trailing chevron for rows that open something. */
@Composable
fun Chevron() {
    Icon(
        painter = painterResource(R.drawable.ic_arrow),
        contentDescription = null,
        tint = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.size(20.dp),
    )
}

fun contentPadding(pad: PaddingValues): PaddingValues =
    PaddingValues(top = pad.calculateTopPadding(), bottom = pad.calculateBottomPadding() + 24.dp)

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
