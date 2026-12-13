package org.pingpimp.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
import org.pingpimp.MainViewModel
import org.pingpimp.R
import org.pingpimp.merge.Engine
import org.pingpimp.merge.Stats

private fun mbit(bytesPerSec: Double) = String.format(Locale.US, "%.1f", bytesPerSec * 8 / 1_000_000)

/** A cleared field removes the cap; invalid input must never silently do that. */
internal fun parseLimitMbps(text: String): Double? {
    val value = text.trim()
    if (value.isEmpty()) return 0.0
    return value.replace(',', '.').toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0.0 }
}

/** Icon that matches a network interface name. */
private fun netIcon(name: String): Int = when {
    name.contains("wifi", true) || name.contains("wlan", true) -> R.drawable.ic_wifi
    name.contains("rmnet", true) || name.contains("ccmni", true) ||
        name.contains("cell", true) || name.contains("data", true) -> R.drawable.ic_cell
    else -> R.drawable.ic_ethernet
}

/**
 * The merge tab: the Wi-Fi + mobile data power switch (moved here from Home,
 * per the WebUI information architecture), the live network list and options.
 * The Networks section only exists while the merge VPN is actually up — the
 * list means nothing with the engine off, so it folds away with the M3E
 * expand/collapse motion and comes back when the networks are merged.
 */
@Composable
fun MergeScreen(vm: MainViewModel, onToggleMerge: () -> Unit, pad: PaddingValues) {
    val phase by Engine.phase.collectAsState()
    val stats by vm.mergeStats.collectAsState()
    val even by vm.evenSplit.collectAsState()
    val pause by vm.autoPause.collectAsState()
    val boot by vm.startOnBoot.collectAsState()
    var editing by remember { mutableStateOf<Stats?>(null) }
    val mergeActive = phase == Engine.Phase.ON || phase == Engine.Phase.PAUSED

    LazyColumn(contentPadding = contentPadding(pad)) {
        item { MergePowerButton(phase, onToggleMerge) }

        // The merge feature card leads: a complete description of what
        // merging does, read before anything it explains - the live
        // networks list and the options section both stand below it (they
        // follow the card, they are not part of it).
        item { MergeAboutCard() }

        item {
            AnimatedVisibility(
                visible = mergeActive,
                enter = fadeIn(tween(Motion.DurationMedium2, easing = Motion.EmphasizedDecelerate)) +
                    expandVertically(tween(Motion.DurationMedium2, easing = Motion.EmphasizedDecelerate)),
                exit = fadeOut(tween(Motion.DurationShort4, easing = Motion.EmphasizedAccelerate)) +
                    shrinkVertically(tween(Motion.DurationShort4, easing = Motion.EmphasizedAccelerate)),
            ) {
                Column {
                    SectionHeader(R.string.merge_networks)
                    GroupedCard(
                        modifier = Modifier.padding(horizontal = ScreenMargin),
                        rows = if (stats.isEmpty()) {
                            listOf({ GroupedRow(headlineContent = { Text(stringResource(R.string.merge_none)) }) })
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
            }
        }

        item { SectionHeader(R.string.merge_options) }
        item {
            GroupedCard(
                modifier = Modifier.padding(horizontal = ScreenMargin),
                rows = listOf(
                    {
                        SwitchRow(
                            R.string.merge_even_split,
                            R.string.merge_even_split_desc,
                            even,
                            icon = R.drawable.ic_merge,
                            info = R.string.info_even_split,
                        ) {
                            vm.setEvenSplit(it)
                        }
                    },
                    {
                        SwitchRow(
                            R.string.merge_auto_pause,
                            R.string.merge_auto_pause_desc,
                            pause,
                            icon = R.drawable.ic_bolt,
                            info = R.string.info_auto_pause,
                        ) {
                            vm.setAutoPause(it)
                        }
                    },
                    {
                        SwitchRow(
                            R.string.merge_boot,
                            R.string.merge_boot_desc,
                            boot,
                            icon = R.drawable.ic_power,
                            info = R.string.info_boot,
                        ) {
                            vm.setStartOnBoot(it)
                        }
                    },
                ),
            )
        }
    }

    editing?.let { s ->
        var text by remember(s.name) { mutableStateOf(if (s.limitMbps > 0) s.limitMbps.toString() else "") }
        val limit = parseLimitMbps(text)
        AlertDialog(
            onDismissRequest = { editing = null },
            title = { Text(stringResource(R.string.merge_limit, s.name)) },
            text = {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    label = { Text(stringResource(R.string.merge_limit_unit)) },
                    isError = limit == null,
                    supportingText = if (limit == null) {
                        { Text(stringResource(R.string.merge_limit_invalid)) }
                    } else null,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                )
            },
            confirmButton = {
                TextButton(
                    enabled = limit != null,
                    onClick = {
                        limit?.let { vm.setLimit(s.name, it) }
                        editing = null
                    },
                ) { Text(stringResource(R.string.ok)) }
            },
            dismissButton = { TextButton(onClick = { editing = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

@Composable
private fun MergeAboutCard(modifier: Modifier = Modifier) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer,
        shape = RoundedCornerShape(28.dp),
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = ScreenMargin),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                OptionIcon(R.drawable.ic_merge)
                Text(
                    text = stringResource(R.string.merge_about_title),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
            Text(
                text = stringResource(R.string.merge_about_body),
                style = MaterialTheme.typography.bodyMedium,
                lineHeight = 20.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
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
        leadingContent = { OptionIcon(netIcon(name)) },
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

@Composable
private fun MergePowerButton(phase: Engine.Phase, onClick: () -> Unit) {
    val active = phase == Engine.Phase.ON || phase == Engine.Phase.PAUSED
    // Container and content crossfade with the MD3 emphasized curve when the
    // merge engine comes up or goes down, instead of snapping.
    val container by animateColorAsState(
        targetValue = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHighest,
        animationSpec = tween(Motion.DurationMedium2, easing = Motion.Emphasized),
        label = "powerContainer",
    )
    val content by animateColorAsState(
        targetValue = if (active) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
        animationSpec = tween(Motion.DurationMedium2, easing = Motion.Emphasized),
        label = "powerContent",
    )
    val shape = if (active) MaterialShapes.Cookie9Sided.toShape() else MaterialShapes.Circle.toShape()
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    // The button settles back with a spring, so a tap feels physical instead
    // of snapping back to rest.
    val pressScale by animateFloatAsState(
        targetValue = if (pressed) 0.92f else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMediumLow,
        ),
        label = "powerScale",
    )
    // Net-merge feedback: while the networks are merged the power button
    // breathes gently, a slow emphasized pulse that reads as "connected".
    val breath = rememberInfiniteTransition(label = "mergeBreath")
    val breathValue by breath.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2400, easing = Motion.Emphasized),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "mergeBreathValue",
    )
    val pulse = if (active) 1f + 0.03f * breathValue else 1f
    // Like the home stat badges: while the merge is up, the cookie-shaped
    // background keeps turning slowly and the glyph stays upright by
    // counter-rotating, so the power button reads as a living shape. When the
    // engine goes down the shape morphs back to a circle, where the angle is
    // invisible, so the reset needs no animation of its own.
    val spin = rememberInfiniteTransition(label = "mergeSpin")
    val spinAngle by spin.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(durationMillis = 12_000, easing = LinearEasing)),
        label = "mergeSpinAngle",
    )
    val angle = if (active) spinAngle else 0f
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 8.dp, bottom = 8.dp),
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
                .size(168.dp)
                .graphicsLayer {
                    scaleX = pressScale * pulse
                    scaleY = pressScale * pulse
                    rotationZ = angle
                },
        ) {
            Box(contentAlignment = Alignment.Center) {
                // The startup spinner and the power glyph trade places with a
                // spring scale, so starting the merge reads as one motion.
                AnimatedContent(
                    targetState = phase,
                    transitionSpec = {
                        (scaleIn(
                            initialScale = 0.6f,
                            animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMedium),
                        ) + fadeIn(tween(Motion.DurationShort4))) togetherWith
                            (scaleOut(
                                targetScale = 0.6f,
                                animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMedium),
                            ) + fadeOut(tween(Motion.DurationShort4)))
                    },
                    label = "powerIcon",
                ) { p ->
                    if (p == Engine.Phase.STARTING) {
                        LoadingIndicator()
                    } else {
                        Icon(
                            painterResource(R.drawable.ic_power),
                            contentDescription = stringResource(R.string.home_merge),
                            modifier = Modifier
                                .size(52.dp)
                                .graphicsLayer { rotationZ = -angle },
                        )
                    }
                }
            }
        }
    }
}

