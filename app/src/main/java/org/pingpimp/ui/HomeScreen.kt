package org.pingpimp.ui

import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.pingpimp.BuildConfig
import org.pingpimp.MainViewModel
import org.pingpimp.R
import org.pingpimp.RootState
import org.pingpimp.tweaks.BannerStore

/**
 * Home tab, laid out like the PingPimp WebUI: rotating banner, connection and
 * root cards, device information, developer card and footer.
 */
@Composable
fun HomeScreen(vm: MainViewModel, onRecheckRoot: () -> Unit, pad: PaddingValues) {
    val root by vm.root.collectAsState()
    val status by vm.status.collectAsState()
    val config by vm.config.collectAsState()

    LazyColumn(
        contentPadding = PaddingValues(
            top = pad.calculateTopPadding(),
            bottom = pad.calculateBottomPadding() + 24.dp,
        ),
    ) {
        item { Banner(config.customBanner) }
        item { StatusCards(root, status.online, status.score, onRecheckRoot) }
        item { DeviceCard(Modifier.padding(top = CardGap)) }
        item { DevCard(Modifier.padding(top = CardGap)) }
        item { HomeFooter() }
    }
}

/* ------------------------------------------------------------------ Banner */

@Composable
private fun Banner(customBanner: String) {
    val messages = stringArrayResource(R.array.banner_messages)
    var index by remember { mutableIntStateOf(messages.indices.random()) }
    LaunchedEffect(messages.size) {
        while (true) {
            delay(7000)
            if (messages.size > 1) index = (messages.indices - index).random()
        }
    }
    // Custom banner (WebUI flow): decode the user-picked file off the main
    // thread; while it is loading the bundled art stays visible, then the
    // swap crossfades.
    val context = LocalContext.current
    var custom by remember(customBanner) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(customBanner) {
        custom = withContext(Dispatchers.IO) {
            BannerStore.currentFile(context, customBanner)
                ?.let { BitmapFactory.decodeFile(it.absolutePath) }
                ?.takeIf { it.width > 0 && it.height > 0 }
                ?.asImageBitmap()
        }
    }
    // Slow Ken Burns drift: the banner art breathes in and out over 14
    // seconds, so the home header always feels alive.
    val zoom = rememberInfiniteTransition(label = "bannerZoom")
    val zoomValue by zoom.animateFloat(
        initialValue = 1f,
        targetValue = 1.06f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 14_000, easing = Motion.Emphasized),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "bannerZoomValue",
    )
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = ScreenMargin)
            .clip(RoundedCornerShape(16.dp)),
    ) {
        Crossfade(
            targetState = custom,
            animationSpec = tween(Motion.DurationMedium2, easing = Motion.EmphasizedDecelerate),
            label = "bannerArt",
        ) { art ->
            if (art != null) {
                Image(
                    bitmap = art,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(180.dp)
                        .graphicsLayer {
                            scaleX = zoomValue
                            scaleY = zoomValue
                        },
                )
            } else {
                Image(
                    painter = painterResource(R.drawable.banner),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(180.dp)
                        .graphicsLayer {
                            scaleX = zoomValue
                            scaleY = zoomValue
                        },
                )
            }
        }
        // The WebUI message strip: a translucent scrim pinned to the bottom.
        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .background(Color.Black.copy(alpha = 0.62f))
                .padding(horizontal = 16.dp, vertical = 8.dp),
            contentAlignment = Alignment.Center,
        ) {
            AnimatedContent(
                targetState = messages[index],
                transitionSpec = {
                    (fadeIn(tween(250)) + slideInVertically(tween(250)) { it / 3 }) togetherWith
                        (fadeOut(tween(200)) + slideOutVertically(tween(200)) { -it / 3 })
                },
                label = "bannerMessage",
            ) { message ->
                Text(
                    text = message,
                    color = Color.White,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/* -------------------------------------------------- Connection + root cards */

/**
 * The side-by-side stat pair below the banner — the M3E split-pane layout.
 * Both cards stretch to equal height via intrinsic measurement.
 */
@Composable
private fun StatusCards(
    root: RootState,
    online: Boolean,
    score: Int,
    onRecheckRoot: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = ScreenMargin, vertical = CardGap)
            .height(IntrinsicSize.Min),
        horizontalArrangement = Arrangement.spacedBy(CardGap),
    ) {
        ConnectionCard(online, score, Modifier.weight(1f).fillMaxHeight())
        RootCard(root, onRecheckRoot, Modifier.weight(1f).fillMaxHeight())
    }
}

@Composable
private fun ConnectionCard(
    online: Boolean,
    score: Int,
    modifier: Modifier = Modifier,
) {
    InfoStatCard(
        label = R.string.home_card_connection,
        value = if (online) score.toString() else "—",
        secondary = stringResource(
            if (online) R.string.home_card_connection_online else R.string.home_card_connection_offline
        ),
        icon = if (online) R.drawable.ic_wifi else R.drawable.ic_cell,
        modifier = modifier,
        valueColor = if (online) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
        iconContainer = MaterialTheme.colorScheme.secondaryContainer,
        iconContent = MaterialTheme.colorScheme.onSecondaryContainer,
    )
}

@Composable
private fun RootCard(root: RootState, onRecheck: () -> Unit, modifier: Modifier = Modifier) {
    val (value, valueColor, detail) = when (root) {
        RootState.CHECKING -> Triple(
            stringResource(R.string.home_root_value_checking),
            MaterialTheme.colorScheme.onSurfaceVariant,
            R.string.home_root_checking,
        )
        RootState.GRANTED -> Triple(
            stringResource(R.string.home_root_value_ok),
            MaterialTheme.colorScheme.primary,
            R.string.home_card_root_ok,
        )
        RootState.MISSING -> Triple(
            stringResource(R.string.home_root_value_missing),
            MaterialTheme.colorScheme.error,
            R.string.home_card_root_missing,
        )
    }
    InfoStatCard(
        label = R.string.home_card_root,
        value = value,
        secondary = stringResource(detail),
        icon = R.drawable.ic_lock,
        modifier = modifier,
        valueColor = valueColor,
        onClick = onRecheck,
    )
}

/* ------------------------------------------------------------ Device info */

@Composable
private fun DeviceCard(modifier: Modifier = Modifier) {
    val values = remember {
        DeviceValues(
            model = Build.MODEL ?: "—",
            version = "v${BuildConfig.VERSION_NAME}",
            android = "${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
            kernel = System.getProperty("os.version") ?: "—",
            chipset = if (Build.VERSION.SDK_INT >= 31) Build.SOC_MODEL ?: Build.HARDWARE ?: "—" else Build.HARDWARE ?: "—",
        )
    }
    val rows = listOf(
        DeviceRow(R.drawable.ic_star, R.string.home_device_version, values.version, primary = true),
        DeviceRow(R.drawable.ic_android, R.string.home_device_android, values.android),
        DeviceRow(R.drawable.ic_chip, R.string.home_device_kernel, values.kernel),
        DeviceRow(R.drawable.ic_laptop, R.string.home_device_chipset, values.chipset),
    )
    GroupedCard(
        modifier = modifier.padding(horizontal = ScreenMargin),
        rows = buildList {
            add { IdentityRow(values.model) }
            rows.forEach { row -> add { DeviceValueRow(row) } }
        },
    )
}

private data class DeviceValues(
    val model: String,
    val version: String,
    val android: String,
    val kernel: String,
    val chipset: String,
)

private data class DeviceRow(val icon: Int, val label: Int, val value: String, val primary: Boolean = false)

/** The WebUI "identity" row: 48dp icon, overline label, 20sp device name. */
@Composable
private fun IdentityRow(model: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 20.dp, end = 20.dp, top = 18.dp, bottom = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        // The M3E badge: the same rotating scalloped flower container the
        // stat cards use, so the device identity reads as one family with them.
        FlowerBadge(icon = R.drawable.ic_phone, badgeSize = 48.dp)
        Column {
            Text(
                text = stringResource(R.string.home_device_model),
                style = MaterialTheme.typography.labelMedium,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = model,
                style = MaterialTheme.typography.titleMedium,
                fontSize = 20.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun DeviceValueRow(row: DeviceRow) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 20.dp, end = 20.dp, top = 13.dp, bottom = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Icon(
                painter = painterResource(row.icon),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
            Text(
                text = stringResource(row.label),
                style = MaterialTheme.typography.bodyMedium,
                fontSize = 14.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Text(
            text = row.value,
            style = MaterialTheme.typography.bodyMedium,
            fontSize = 14.sp,
            fontWeight = if (row.primary) FontWeight.SemiBold else FontWeight.Medium,
            color = if (row.primary) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.End,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/* -------------------------------------------------------------- Dev card */

private const val GITHUB_URL = "https://github.com/fuckyoustan"
private const val TELEGRAM_URL = "tg://resolve?domain=EverythingAboutArchive"
private const val TELEGRAM_WEB_URL = "https://t.me/EverythingAboutArchive"

@Composable
private fun DevCard(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = ScreenMargin),
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Image(
                    painter = painterResource(R.drawable.dev_avatar),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .size(56.dp)
                        .clip(CircleShape),
                )
                Column {
                    Text(
                        text = stringResource(R.string.dev_username),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = stringResource(R.string.dev_desc),
                        style = MaterialTheme.typography.bodySmall,
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                FilledTonalButton(
                    onClick = { context.openUri(GITHUB_URL) },
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp),
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_code),
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.size(8.dp))
                    Text(stringResource(R.string.dev_github))
                }
                FilledTonalButton(
                    onClick = { context.openUri(TELEGRAM_URL, TELEGRAM_WEB_URL) },
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp),
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_send),
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.size(8.dp))
                    Text(stringResource(R.string.dev_telegram))
                }
            }
        }
    }
}

private fun android.content.Context.openUri(uri: String, fallback: String? = null) {
    val tryOpen: (String) -> Boolean = { target ->
        runCatching {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(target)))
            true
        }.getOrDefault(false)
    }
    if (!tryOpen(uri) && fallback != null) tryOpen(fallback)
}

/* ---------------------------------------------------------------- Footer */

@Composable
private fun HomeFooter() {
    Text(
        text = stringResource(R.string.home_footer),
        style = MaterialTheme.typography.bodySmall,
        fontSize = 12.sp,
        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f),
        textAlign = TextAlign.Center,
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 16.dp, bottom = 8.dp),
    )
}
