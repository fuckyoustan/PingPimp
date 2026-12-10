package org.pingpimp.ui

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Scaffold
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposePath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import org.pingpimp.R
import org.pingpimp.tweaks.Preset
import org.pingpimp.tweaks.Toggle
import kotlin.math.min
import kotlinx.coroutines.launch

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

    /** AZenith's heavier settle for push/pop screen moves (upstream Transitions.kt). */
    val ZenithDecelerate = androidx.compose.animation.core.CubicBezierEasing(0.2f, 0.85f, 0.7f, 1f)

    const val DurationShort4 = 200
    const val DurationMedium2 = 300
    const val DurationMedium3 = 350

    /** AZenith's screen transition duration — 450ms at 1x animation scale. */
    const val ZenithTransition = 450

    /** AZenith's push/pop trimmed for tab switches — 350ms at 1x animation scale. */
    const val TabTransition = 350
}

/**
 * The M3E motion scheme — Material 3 Expressive's own springs
 * (`MotionScheme.expressive()`): a 0.8-damped 380-stiffness default for spatial
 * moves, a whip-fast 0.6/800 for exits, and critically damped 1.0/1600 fades.
 * Sub-screen pushes and the receding tab below speak this one language, so the
 * window and everything under it settle on the same spring.
 */
val ExpressiveMotion = MotionScheme.expressive()

/** Screen margin used by grouped cards and chip rows. */
val ScreenMargin = 16.dp

/** Vertical gap between grouped cards, as in the WebUI stylesheet. */
val CardGap = 12.dp

/**
 * The sub-screen window, AZenith's subscreen pattern: a pushed screen owns the
 * whole window — its own Scaffold and top bar (title, back arrow) over an
 * opaque surface — so nothing of the tab it pushed over shows through
 * mid-flight. The bar is small and pinned: its height never changes while the
 * content scrolls, so the padding below it is constant and no card can ever
 * collide with or stack under the header on the way down or back up — the
 * collapse-and-regrow dance of a large flexible bar is what made them fight.
 * Content simply passes beneath the pinned bar, which tints itself with the
 * scrolled container color as it overlaps.
 */
@Composable
fun SubScreenScaffold(
    title: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable (PaddingValues) -> Unit,
) {
    val scroll = TopAppBarDefaults.pinnedScrollBehavior()
    Scaffold(
        modifier = modifier
            .fillMaxSize()
            .nestedScroll(scroll.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = title,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            painter = painterResource(R.drawable.ic_arrow_back),
                            contentDescription = stringResource(R.string.cd_back),
                        )
                    }
                },
                scrollBehavior = scroll,
            )
        },
    ) { pad ->
        content(pad)
    }
}

/**
 * Corner shape of row [index] inside a group of [count] rows, following the
 * WebUI group tokens: 28dp outer corners, 7dp inner corners.
 */
fun groupRowShape(index: Int, count: Int, outer: androidx.compose.ui.unit.Dp = 28.dp, inner: androidx.compose.ui.unit.Dp = 7.dp): Shape {
    return when {
        count <= 1 -> RoundedCornerShape(outer)
        index == 0 && index == count - 1 -> RoundedCornerShape(outer)
        index == 0 -> RoundedCornerShape(topStart = outer, topEnd = outer, bottomStart = inner, bottomEnd = inner)
        index == count - 1 -> RoundedCornerShape(topStart = inner, topEnd = inner, bottomStart = outer, bottomEnd = outer)
        else -> RoundedCornerShape(inner)
    }
}

/**
 * A grouped list container: rows sit on [container] (surfaceContainer by
 * default) and share one rounded silhouette, the way the WebUI groups related
 * rows. The 2dp hairline gaps between rows read as the card's dividers.
 */
@Composable
fun GroupedCard(
    rows: List<@Composable () -> Unit>,
    modifier: Modifier = Modifier,
    outer: androidx.compose.ui.unit.Dp = 28.dp,
    inner: androidx.compose.ui.unit.Dp = 7.dp,
    container: Color = MaterialTheme.colorScheme.surfaceContainer,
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
                    .clip(groupRowShape(index, rows.size, outer, inner))
                    .background(container),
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

/**
 * WebUI `pp-option-icon`: a plain icon in the primary color, no container,
 * 26dp slot with a 22dp glyph.
 */
@Composable
fun OptionIcon(
    @DrawableRes icon: Int,
    modifier: Modifier = Modifier,
    tint: Color = MaterialTheme.colorScheme.primary,
) {
    Box(modifier = modifier.size(26.dp), contentAlignment = Alignment.Center) {
        Icon(
            painter = painterResource(icon),
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(22.dp),
        )
    }
}

/**
 * WebUI `pp-option` row: leading plain icon, a 16sp/500 title, a 13sp
 * description clamped to two lines, and a trailing control slot. The whole
 * row can act as a button when [onClick] is set.
 */
@Composable
fun OptionRow(
    @StringRes title: Int,
    @StringRes description: Int? = null,
    @DrawableRes icon: Int? = null,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    @StringRes info: Int? = null,
    onClick: (() -> Unit)? = null,
    trailingContent: (@Composable () -> Unit)? = null,
) {
    val titleText = stringResource(title)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(enabled = enabled, onClick = onClick) else Modifier)
            .padding(start = 20.dp, end = 20.dp, top = 15.dp, bottom = 15.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        icon?.let {
            OptionIcon(icon = it, tint = if (enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Column(Modifier.weight(1f)) {
            // The info mark rides inside the title line, right after the text,
            // so it reads as part of the option's name instead of competing
            // with the trailing control.
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = titleText,
                    style = MaterialTheme.typography.bodyLarge,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                info?.let {
                    InfoHintButton(
                        title = titleText,
                        text = stringResource(it),
                        modifier = Modifier.padding(start = 6.dp),
                    )
                }
            }
            description?.let {
                Text(
                    text = stringResource(it),
                    style = MaterialTheme.typography.bodySmall,
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        trailingContent?.let {
            Box(contentAlignment = Alignment.Center) { it() }
        }
    }
}

/** A whole-row switch setting inside a [GroupedCard], WebUI option styling. */
@Composable
fun SwitchRow(
    @StringRes title: Int,
    @StringRes description: Int?,
    checked: Boolean,
    enabled: Boolean = true,
    @DrawableRes icon: Int? = null,
    @StringRes info: Int? = null,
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
            .padding(start = 20.dp, end = 20.dp, top = 15.dp, bottom = 15.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        icon?.let {
            OptionIcon(icon = it, tint = if (enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = stringResource(title),
                    style = MaterialTheme.typography.bodyLarge,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Medium,
                    color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f, fill = false),
                )
                info?.let {
                    InfoHintButton(
                        title = stringResource(title),
                        text = stringResource(it),
                        modifier = Modifier.padding(start = 6.dp),
                    )
                }
            }
            description?.let {
                Text(
                    text = stringResource(it),
                    style = MaterialTheme.typography.bodySmall,
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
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

/** Section label above groups and chip rows (WebUI `pp-section-title`). */
@Composable
fun SectionHeader(@StringRes title: Int) {
    Text(
        text = stringResource(title),
        style = MaterialTheme.typography.titleSmall,
        fontSize = 13.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.4.sp,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(
            start = ScreenMargin + 4.dp,
            end = ScreenMargin + 4.dp,
            top = 22.dp,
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

/* ---------------------------------------------------- Option info popup */

/**
 * The VenForce WebUI `.hi` info mark: a small 20dp round button with a 13dp
 * glyph that sits right beside the option's title. Tapping it opens a popup
 * card ([InfoPopupCard]) with the option's full description, so long
 * explanations never have to fit inside the row itself.
 */
@Composable
fun InfoHintButton(title: String, text: String, modifier: Modifier = Modifier) {
    var open by remember { mutableStateOf(false) }
    Box(
        modifier = modifier
            .size(20.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
            .clickable { open = true },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painter = painterResource(R.drawable.ic_info),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(13.dp),
        )
    }
    if (open) {
        Dialog(onDismissRequest = { open = false }) {
            InfoPopupCard(title = title, text = text, onDismiss = { open = false })
        }
    }
}

/**
 * The popup an option's info mark opens: a 28dp-cornered card with a tonal
 * info mark, the option's name, its full description, and one stadium OK
 * button — the same silhouette the app's other cards use.
 */
@Composable
fun InfoPopupCard(title: String, text: String, onDismiss: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(28.dp),
        // The WebUI dialog surface: cards that float above the page sit one
        // tone higher than the surface-container page cards.
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Column(
            modifier = Modifier.padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .background(MaterialTheme.colorScheme.primaryContainer, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_info),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.size(18.dp),
                    )
                }
                Text(
                    text = title,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                text = text,
                fontSize = 14.sp,
                lineHeight = 20.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Button(
                onClick = onDismiss,
                shape = RoundedCornerShape(percent = 50),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 2.dp)
                    .height(48.dp),
            ) {
                Text(stringResource(R.string.ok))
            }
        }
    }
}

/* ------------------------------------------------------ AZenith-style swap */

/** Shared duration so the value crossfade, its blur and the color stay in step. */
private const val BlurCrossfadeMillis = 600

/** Blur radius the value crossfade passes through on its way in or out. */
private val BlurCrossfadeRadius = 6.dp

/**
 * AZenith's BlurCrossfadeText, ported for the stat cards' hero value: the
 * outgoing string blurs away while fading out, the incoming one resolves
 * from the same blur while fading in, so a stat change reads as one soft
 * motion instead of a hard glyph swap. The blur is per-content — each side
 * of the crossfade owns its own animatable — and the screen's very first
 * composition renders sharp instead of visibly resolving from a blur.
 */
@Composable
private fun BlurCrossfadeText(
    text: String,
    color: Color,
    fontSize: TextUnit,
    lineHeight: TextUnit,
) {
    val firstComposition = remember { mutableStateOf(true) }
    AnimatedContent(
        targetState = text,
        transitionSpec = {
            // Let the hero's bounds travel between the two strings instead
            // of snapping to the new width in a single frame.
            fadeIn(animationSpec = tween(BlurCrossfadeMillis)) togetherWith
                fadeOut(animationSpec = tween(BlurCrossfadeMillis)) using
                SizeTransform(clip = false) { _, _ -> tween(BlurCrossfadeMillis) }
        },
        label = "statValue",
    ) { v ->
        val arriving = transition.targetState != EnterExitState.PostExit
        val blur = remember {
            Animatable(
                initialValue = if (arriving && !firstComposition.value) BlurCrossfadeRadius else 0.dp,
                typeConverter = Dp.VectorConverter,
            )
        }
        LaunchedEffect(arriving) {
            if (firstComposition.value) {
                firstComposition.value = false
                return@LaunchedEffect
            }
            blur.animateTo(
                targetValue = if (arriving) 0.dp else BlurCrossfadeRadius,
                animationSpec = tween(BlurCrossfadeMillis),
            )
        }
        Text(
            text = v,
            color = color,
            fontSize = fontSize,
            lineHeight = lineHeight,
            fontWeight = FontWeight.Normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.blur(
                radius = blur.value,
                edgeTreatment = BlurredEdgeTreatment.Unbounded,
            ),
        )
    }
}

/* -------------------------------------------------- Reference-style stat card */

/**
 * The reference design's default icon badge: a six-petal flower/scallop
 * shape, drawn as the union of a center circle and six petal circles so no
 * extra shape library is needed. The petals reach the box edge
 * (distance + petal = 1.0), so the ink fills the badge's declared size.
 */
private val FlowerBadgeShape = blobShape(petals = 6, center = 0.575f, distance = 0.475f, petal = 0.525f)

/** Connection card badge: a scallop circle with five soft, smooth petals. */
val ScallopBadgeShape = blobShape(petals = 5, center = 0.82f, distance = 0.56f, petal = 0.44f)

/** Root card badge: the reference's 4-lobed clover / pinched squircle. */
val CloverBadgeShape = blobShape(petals = 4, center = 0.395f, distance = 0.474f, petal = 0.526f)

/**
 * Connection card corner scallop: the same five-petal icon-background blob
 * as [ScallopBadgeShape], rotated so one petal aims straight at the card's
 * top-right corner. [InfoStatCard] shows only 70% of it.
 */
val CornerScallopShape = blobShape(petals = 5, center = 0.82f, distance = 0.56f, petal = 0.44f, rotationDeg = -45f)

/**
 * Root card corner scallop: the same four-petal clover as [CloverBadgeShape],
 * rotated so one petal points into the card's top-right corner while the
 * other three petals stay whole inside the tile.
 */
val CornerCloverShape = blobShape(petals = 4, center = 0.395f, distance = 0.474f, petal = 0.526f, rotationDeg = -45f)

/** Builds a [Shape] from [blobPath] so the whole blob family shares one factory. */
private fun blobShape(
    petals: Int,
    center: Float,
    distance: Float,
    petal: Float,
    rotationDeg: Float = 0f,
): Shape = object : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: androidx.compose.ui.unit.Density): Outline =
        Outline.Generic(blobPath(size, petals, center, distance, petal, rotationDeg))
}

/**
 * One blob of [petals] circles unioned around a center circle — the scalloped
 * M3E cookie family, drawn without an extra shape dependency. Every member
 * is proportioned so [distance] + [petal] = 1.0: the ink reaches the box's
 * edge and the shape fills its declared size instead of undersizing it.
 */
private fun blobPath(
    size: Size,
    petals: Int,
    center: Float,
    distance: Float,
    petal: Float,
    rotationDeg: Float = 0f,
): Path {
    val native = android.graphics.Path()
    val cx = size.width / 2f
    val cy = size.height / 2f
    val r = min(size.width, size.height) / 2f
    native.addCircle(cx, cy, r * center, android.graphics.Path.Direction.CW)
    // Canvas angles grow clockwise with y pointing down, so -45 degrees is
    // the top-right diagonal — the one a corner blob aims a petal along.
    val base = Math.toRadians(rotationDeg.toDouble())
    repeat(petals) { i ->
        val angle = base + 2.0 * Math.PI * i / petals
        val px = (cx + r * distance * Math.cos(angle)).toFloat()
        val py = (cy + r * distance * Math.sin(angle)).toFloat()
        val petalCircle = android.graphics.Path().apply { addCircle(px, py, r * petal, android.graphics.Path.Direction.CW) }
        val union = android.graphics.Path()
        union.op(native, petalCircle, android.graphics.Path.Op.UNION)
        native.set(union)
    }
    return native.asComposePath()
}

/**
 * Flower-shaped tonal icon badge used by the reference-style stat cards.
 * The organic background blob slowly turns (12s per lap, linear) while the
 * glyph on top stays upright and legible — the card's corner scallop is the
 * calm, static part (see [InfoStatCard]).
 */
@Composable
fun FlowerBadge(
    @DrawableRes icon: Int,
    modifier: Modifier = Modifier,
    container: Color = MaterialTheme.colorScheme.primaryContainer,
    content: Color = MaterialTheme.colorScheme.onPrimaryContainer,
    badgeSize: Dp = 56.dp,
    shape: Shape = FlowerBadgeShape,
) {
    val badgeSpin = rememberInfiniteTransition(label = "badgeSpin")
    val badgeAngle by badgeSpin.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(durationMillis = 12_000, easing = LinearEasing)),
        label = "badgeAngle",
    )
    Box(
        modifier = modifier.size(badgeSize),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .matchParentSize()
                .graphicsLayer { rotationZ = badgeAngle }
                .background(container, shape),
        )
        Icon(
            painter = painterResource(icon),
            contentDescription = null,
            tint = content,
            modifier = Modifier.size(badgeSize * 0.50f),
        )
    }
}

/* ------------------------------------------------- VenForce-style sheet picker */

/**
 * A VenForce-WebUI-style selector row: leading icon, the setting name with a
 * short description under it (matching the other option rows), and the active
 * value right-aligned before a chevron. Tapping opens the options in a
 * bottom sheet (see [VenSheetPicker]) instead of an anchored menu.
 */
@Composable
fun <T> SheetListRow(
    @StringRes title: Int,
    current: T,
    entries: List<Pair<T, String>>,
    @DrawableRes icon: Int,
    onPick: (T) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    sheetTitle: String? = null,
    @StringRes description: Int? = null,
    @StringRes info: Int? = null,
) {
    var open by remember { mutableStateOf(false) }
    val currentLabel = entries.firstOrNull { it.first == current }?.second
        ?: entries.firstOrNull()?.second.orEmpty()
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable(enabled = enabled) { open = true }
            .padding(start = 20.dp, end = 20.dp, top = 15.dp, bottom = 15.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        OptionIcon(
            icon = icon,
            tint = if (enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = stringResource(title),
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Medium,
                    color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                info?.let {
                    InfoHintButton(
                        title = stringResource(title),
                        text = stringResource(it),
                        modifier = Modifier.padding(start = 6.dp),
                    )
                }
            }
            description?.let {
                Text(
                    text = stringResource(it),
                    style = MaterialTheme.typography.bodySmall,
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Text(
            text = currentLabel,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.widthIn(max = 148.dp),
        )
        Chevron()
    }
    if (open) {
        VenSheetPicker(
            title = sheetTitle ?: stringResource(title),
            current = current,
            entries = entries,
            onPick = {
                open = false
                onPick(it)
            },
            onDismiss = { open = false },
        )
    }
}

/**
 * The VenForce WebUI language sheet, rebuilt in Compose: a modal bottom
 * sheet with a grab handle, a bold header carrying the setting name and a
 * round close button, optional [tools] between the header and the list, and
 * the options rendered with the exact same grouped-card silhouette the main
 * screens use (rows on surfaceContainer with 28dp/7dp grouped corners and
 * hairline gaps) with a check springing in on the active entry. Picking an
 * option slides the sheet away first, the way the WebUI sheet does.
 */
@Composable
fun <T> VenSheetPicker(
    title: String,
    current: T?,
    entries: List<Pair<T, String>>,
    onPick: (T) -> Unit,
    onDismiss: () -> Unit,
    tools: (@Composable () -> Unit)? = null,
    supporting: ((T) -> String)? = null,
) {
    val sheetState = rememberModalBottomSheetState()
    val scope = rememberCoroutineScope()
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        VenSheetHeader(title = title, onClose = { scope.launch { sheetState.hide(); onDismiss() } })
        tools?.let { tool ->
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 16.dp, top = 4.dp),
            ) { tool() }
        }
        // The dropdown list sits on the page-card tone so the options read
        // as the same surface-container cards every page uses; the hairline
        // gaps between them keep the divider style the page cards use.
        GroupedCard(
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 24.dp),
            container = MaterialTheme.colorScheme.surfaceContainer,
            rows = entries.map { (value, text) ->
                {
                    SheetOptionRow(
                        label = text,
                        supporting = supporting?.invoke(value),
                        selected = value == current,
                        onClick = { scope.launch { sheetState.hide(); onPick(value) } },
                    )
                }
            },
        )
    }
}

/**
 * The VenForce sheet header: a 20sp bold title and a 30dp round close button
 * on the trailing end.
 */
@Composable
fun VenSheetHeader(title: String, onClose: () -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 20.dp, end = 16.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = title,
            fontSize = 20.sp,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Box(
            modifier = Modifier
                .size(30.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                .clickable(onClick = onClose),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_close),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(16.dp),
            )
        }
    }
}

/**
 * One option row inside a sheet's grouped list: the label, optional supporting
 * text under it, and a check that springs in on the active entry.
 */
@Composable
fun SheetOptionRow(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    supporting: String? = null,
) {
    // The VenForce WebUI sheet row: the dropdown list keeps its own calm
    // metrics (16dp side padding, 12dp vertical padding, 16sp label), so it
    // reads as the reference sheet's list, not as a settings option card.
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .heightIn(min = 52.dp)
            .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = label,
                fontSize = 16.sp,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            supporting?.let {
                Text(
                    text = it,
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        AnimatedVisibility(
            visible = selected,
            enter = scaleIn(spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMedium)) +
                fadeIn(tween(Motion.DurationShort4)),
            exit = scaleOut(spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMedium)) +
                fadeOut(tween(Motion.DurationShort4)),
            modifier = Modifier.padding(start = 12.dp),
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_check),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

/**
 * A stat card in the reference design's style ("Android version" /
 * "Security update"): a near-square tile that keeps its side equal so the
 * side-by-side pair reads as two balanced tiles (the guide's content-based
 * height option — its 48dp badge plus 36-40sp value need every dp a square
 * offers on half-width phone tiles). Inside, the icon's organic badge sits
 * top-left and slowly turns while its glyph stays upright, the top-right
 * corner blooms the same scallop family as that icon background at 70%
 * visibility — the
 * connection card carries the 5-petal scallop, the root card the 4-lobe
 * clover — tone-on-tone and perfectly still, and a small
 * label under a big regular-weight value that swaps
 * with the AZenith blur crossfade stays pinned to the bottom on the
 * 28dp-cornered surface. Tapping squishes the whole tile with an
 * expressive spring instead of the default square ripple.
 */
@Composable
fun InfoStatCard(
    @StringRes label: Int,
    value: String,
    @DrawableRes icon: Int,
    modifier: Modifier = Modifier,
    valueColor: Color = MaterialTheme.colorScheme.onSurface,
    iconContainer: Color = MaterialTheme.colorScheme.primaryContainer,
    iconContent: Color = MaterialTheme.colorScheme.onPrimaryContainer,
    badgeShape: Shape = FlowerBadgeShape,
    cornerShape: Shape = FlowerBadgeShape,
    onClick: (() -> Unit)? = null,
) {
    // AZenith's expressive press: the tile squishes on a bouncy spring
    // (0.52 damping, 500 stiffness) and the default indication is switched
    // off, so the rounded card never flashes a square ripple again.
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val pressScale by animateFloatAsState(
        targetValue = if (pressed) 0.92f else 1f,
        animationSpec = spring(dampingRatio = 0.52f, stiffness = 500f),
        label = "statCardPress",
    )
    Surface(
        shape = RoundedCornerShape(28.dp),
        // The same surface as the WebUI page cards (surface-container), so
        // the pair blends with the rest of the UI; the corner scallop keeps
        // its own, higher tone.
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = modifier
            .fillMaxWidth()
            .aspectRatio(1f)
            .graphicsLayer {
                scaleX = pressScale
                scaleY = pressScale
            }
            .then(
                if (onClick != null) {
                    Modifier.clickable(
                        interactionSource = interaction,
                        indication = null,
                        onClick = onClick,
                    )
                } else {
                    Modifier
                }
            ),
    ) {
        // The card face clips its decor to the surface's own rounded shape:
        // the corner scallop deliberately bleeds past the top and right
        // edges, and only what is inside the 28dp-rounded tile survives —
        // the blob reads as if it grows out of the corner itself.
        BoxWithConstraints(modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp))) {
            // Every metric is a fraction of the tile, so the pair stays
            // balanced from small phones to tablets: the badge lands at the
            // guide's 48dp with a 24dp glyph on a typical phone (capped at
            // 60dp), the hero value grows with the tile (capped at 40sp),
            // and the corner scallop spans 48% of the card's width.
            val inset = maxWidth * 0.085f
            val badge = (maxWidth * 0.30f).coerceAtMost(60.dp)
            val hero = (maxWidth.value * 0.21f).coerceAtMost(40f)
            // The corner scallop: the card's own icon-background blob — the
            // 5-petal scallop on the connection card, the 4-lobe clover on
            // the root card — rotated so one petal aims into the corner. The
            // box is 68% of the tile and is pushed 30% of itself (20% of the
            // tile) past the card's top and right edges: exactly 70% of the
            // blob's size stays inside, the clip trims the rest away, and
            // the corner-aimed petal leads the bloom out of the corner point.
            val scallop = maxWidth * 0.68f
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .offset(x = scallop * 0.30f, y = -scallop * 0.30f)
                    .size(scallop)
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest, cornerShape),
            )
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(inset),
            ) {
                FlowerBadge(
                    icon = icon,
                    container = iconContainer,
                    content = iconContent,
                    badgeSize = badge,
                    shape = badgeShape,
                )
                Spacer(Modifier.weight(1f))
                Text(
                    text = stringResource(label),
                    fontSize = 14.sp,
                    lineHeight = 16.sp,
                    fontWeight = FontWeight.Normal,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(6.dp))
                val animatedValueColor by animateColorAsState(
                    targetValue = valueColor,
                    animationSpec = tween(BlurCrossfadeMillis),
                    label = "statValueColor",
                )
                BlurCrossfadeText(
                    text = value,
                    color = animatedValueColor,
                    fontSize = hero.sp,
                    lineHeight = (hero * 1.1f).sp,
                )
            }
        }
    }
}

/** M3E wavy loading indicator centered in a slot, with an optional label. */
@Composable
fun LoadingBox(@StringRes label: Int? = null, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 64.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        LoadingIndicator()
        label?.let {
            Text(
                text = stringResource(it),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/* ----------------------------------------------- M3E shape-morph toggle button */

/**
 * The M3E shape-morphing toggle button (m3.material.io/components/buttons):
 * fully round at rest, its container morphs toward a square while pressed and
 * settles into a rounded square when selected, both with expressive springs.
 * A check scales in next to the label of the selected option.
 */
@Composable
fun MorphToggleButton(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    @DrawableRes icon: Int? = null,
    enabled: Boolean = true,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    // Round (50%) at rest, rounded square (20%) when selected; pressing
    // squishes the corners further toward the square shape.
    val rest = if (selected) 20f else 50f
    val corner by animateFloatAsState(
        targetValue = if (pressed) rest * 0.78f else rest,
        animationSpec = spring(dampingRatio = Spring.DampingRatioLowBouncy, stiffness = Spring.StiffnessMedium),
        label = "morphCorner",
    )
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.94f else 1f,
        animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMedium),
        label = "morphScale",
    )
    val container by animateColorAsState(
        targetValue = if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerHighest,
        animationSpec = tween(Motion.DurationMedium2, easing = Motion.Emphasized),
        label = "morphContainer",
    )
    val contentColor by animateColorAsState(
        targetValue = if (selected) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
        animationSpec = tween(Motion.DurationMedium2, easing = Motion.Emphasized),
        label = "morphContent",
    )
    Surface(
        onClick = onClick,
        enabled = enabled,
        interactionSource = interaction,
        shape = RoundedCornerShape(percent = corner.toInt()),
        color = container,
        contentColor = contentColor,
        modifier = modifier
            .height(40.dp)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            },
    ) {
        Row(
            modifier = Modifier.padding(horizontal = if (selected) 20.dp else 18.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        ) {
            AnimatedVisibility(
                visible = selected,
                enter = scaleIn(spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMedium)) +
                    fadeIn(tween(Motion.DurationShort4)),
                exit = scaleOut(spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMedium)) +
                    fadeOut(tween(Motion.DurationShort4)),
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_check),
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
            }
            icon?.let {
                Icon(
                    painter = painterResource(it),
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
            }
            Text(
                text = text,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/* ----------------------------------------------- WebUI module-tab segment button */

/**
 * Position of a button inside a WebUI segment pair: [FIRST] rounds its
 * leading (outer) corners, [LAST] its trailing ones, and a button without a
 * side keeps all four — the asymmetric silhouette the WebUI module tabs use.
 */
enum class SegmentSide { FIRST, LAST }

/**
 * The YukiZygisk WebUI module tab (its Zygisk / Native pair): a 48dp-tall
 * segment that fills its half of the row. At rest it is a flat
 * surface-container-high shape whose outer corners sit at 26dp while the
 * inner pair stays 16dp; the selected tab fills with the primary color, every
 * corner settles to 26dp, and an 18dp check scales in ahead of the label —
 * the check slot is always reserved so the label never shifts, the way the
 * WebUI keeps the span in flow at zero opacity. A press squishes the whole
 * segment to 96%, the WebUI's :active scale.
 */
@Composable
fun SegmentTabButton(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    side: SegmentSide? = null,
    enabled: Boolean = true,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.96f else 1f,
        animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMedium),
        label = "segmentScale",
    )
    // The inner corners travel 16dp -> 26dp as the tab is selected; the outer
    // pair is already 26dp, so the shape opens toward the selected silhouette
    // the same way the WebUI transitions its border-radius.
    val innerCorner by animateFloatAsState(
        targetValue = if (selected) 26f else 16f,
        animationSpec = spring(dampingRatio = Spring.DampingRatioLowBouncy, stiffness = Spring.StiffnessMedium),
        label = "segmentCorner",
    )
    val container by animateColorAsState(
        targetValue = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHigh,
        animationSpec = tween(Motion.DurationMedium2, easing = Motion.Emphasized),
        label = "segmentContainer",
    )
    val contentColor by animateColorAsState(
        targetValue = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
        animationSpec = tween(Motion.DurationMedium2, easing = Motion.Emphasized),
        label = "segmentContent",
    )
    val shape = when (side) {
        SegmentSide.FIRST -> RoundedCornerShape(
            topStart = 26.dp,
            topEnd = innerCorner.dp,
            bottomEnd = innerCorner.dp,
            bottomStart = 26.dp,
        )

        SegmentSide.LAST -> RoundedCornerShape(
            topStart = innerCorner.dp,
            topEnd = 26.dp,
            bottomEnd = 26.dp,
            bottomStart = innerCorner.dp,
        )

        null -> RoundedCornerShape(26.dp)
    }
    Surface(
        onClick = onClick,
        enabled = enabled,
        interactionSource = interaction,
        shape = shape,
        color = container,
        contentColor = contentColor,
        modifier = modifier
            .height(48.dp)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            },
    ) {
        // The reserved check slot: opacity eases over the WebUI's short motion
        // while the glyph springs from .7 to full size.
        val checkAlpha by animateFloatAsState(
            targetValue = if (selected) 1f else 0f,
            animationSpec = tween(Motion.DurationShort4),
            label = "segmentCheckAlpha",
        )
        val checkScale by animateFloatAsState(
            targetValue = if (selected) 1f else 0.7f,
            animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMedium),
            label = "segmentCheckScale",
        )
        Row(
            modifier = Modifier.padding(horizontal = 18.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp, Alignment.CenterHorizontally),
        ) {
            Box(
                modifier = Modifier
                    .size(18.dp)
                    .graphicsLayer {
                        alpha = checkAlpha
                        scaleX = checkScale
                        scaleY = checkScale
                    },
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_check),
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
            }
            Text(
                text = text,
                style = MaterialTheme.typography.labelLarge,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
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
    Toggle.IPV6_OPTIMIZE -> R.string.t_ipv6opt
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
    Toggle.IPV6_OPTIMIZE -> R.string.d_ipv6opt
    Toggle.NIC_OFFLOAD_OFF -> R.string.d_nic
    Toggle.IRQ_AFFINITY -> R.string.d_irq
    Toggle.KSOFT_BOOST -> R.string.d_ksoft
    Toggle.WIFI_LOW_JITTER -> R.string.d_wifips
    Toggle.CONNTRACK -> R.string.d_conntrack
    Toggle.TRAFFIC_CONTROL -> R.string.d_tc
}

/** The full description each toggle's info mark opens in a popup card. */
@StringRes
fun Toggle.info(): Int = when (this) {
    Toggle.NET_STATE -> R.string.info_net_state
    Toggle.DATA_SAVER -> R.string.info_saver
    Toggle.IPV6_OFF -> R.string.info_ipv6
    Toggle.IPV6_OPTIMIZE -> R.string.info_ipv6opt
    Toggle.NIC_OFFLOAD_OFF -> R.string.info_nic
    Toggle.IRQ_AFFINITY -> R.string.info_irq
    Toggle.KSOFT_BOOST -> R.string.info_ksoft
    Toggle.WIFI_LOW_JITTER -> R.string.info_wifips
    Toggle.CONNTRACK -> R.string.info_conntrack
    Toggle.TRAFFIC_CONTROL -> R.string.info_tc
}

/** Icons for the toggle rows, mirroring the WebUI option icons. */
@DrawableRes
fun Toggle.icon(): Int = when (this) {
    Toggle.NET_STATE -> R.drawable.ic_ethernet
    Toggle.DATA_SAVER -> R.drawable.ic_cell
    // The two IPv6 rows share the globe: they read as one pair in the list.
    Toggle.IPV6_OFF -> R.drawable.ic_globe
    Toggle.IPV6_OPTIMIZE -> R.drawable.ic_globe
    Toggle.NIC_OFFLOAD_OFF -> R.drawable.ic_chip
    Toggle.IRQ_AFFINITY -> R.drawable.ic_core
    Toggle.KSOFT_BOOST -> R.drawable.ic_bolt
    Toggle.WIFI_LOW_JITTER -> R.drawable.ic_wifi
    Toggle.CONNTRACK -> R.drawable.ic_apps
    Toggle.TRAFFIC_CONTROL -> R.drawable.ic_tune
}
