package org.pingpimp.ui

import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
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
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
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
import kotlinx.coroutines.delay
import org.pingpimp.BuildConfig
import org.pingpimp.MainViewModel
import org.pingpimp.R
import org.pingpimp.RootState

/**
 * Home tab, laid out like the PingPimp WebUI: rotating banner, connection and
 * root cards, device information, developer card and footer.
 */
@Composable
fun HomeScreen(vm: MainViewModel, onRecheckRoot: () -> Unit, pad: PaddingValues) {
    val root by vm.root.collectAsState()
    val status by vm.status.collectAsState()

    LazyColumn(
        contentPadding = PaddingValues(
            top = pad.calculateTopPadding(),
            bottom = pad.calculateBottomPadding() + 24.dp,
        ),
    ) {
        item { Banner() }
        item { StatusCards(root, status.online, status.score, status.rttMs, status.lossPct, onRecheckRoot) }
        item { DeviceCard(Modifier.padding(top = CardGap)) }
        item { DevCard(Modifier.padding(top = CardGap)) }
        item { HomeFooter() }
    }
}

/* ------------------------------------------------------------------ Banner */

@Composable
private fun Banner() {
    val messages = stringArrayResource(R.array.banner_messages)
    var index by remember { mutableIntStateOf(messages.indices.random()) }
    LaunchedEffect(messages.size) {
        while (true) {
            delay(7000)
            if (messages.size > 1) index = (messages.indices - index).random()
        }
    }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = ScreenMargin)
            .clip(RoundedCornerShape(16.dp)),
    ) {
        Image(
            painter = painterResource(R.drawable.banner),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .fillMaxWidth()
                .height(180.dp),
        )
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

@Composable
private fun StatusCards(
    root: RootState,
    online: Boolean,
    score: Int,
    rttMs: Int,
    lossPct: Int,
    onRecheckRoot: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = ScreenMargin, vertical = CardGap),
        horizontalArrangement = Arrangement.spacedBy(CardGap),
    ) {
        ConnectionCard(online, score, rttMs, lossPct, Modifier.weight(1f))
        RootCard(root, onRecheckRoot, Modifier.weight(1f))
    }
}

@Composable
private fun ConnectionCard(
    online: Boolean,
    score: Int,
    rttMs: Int,
    lossPct: Int,
    modifier: Modifier = Modifier,
) {
    SquareCard(modifier) {
        IdentityIcon(
            icon = if (online) R.drawable.ic_wifi else R.drawable.ic_cell,
            container = MaterialTheme.colorScheme.secondaryContainer,
            content = MaterialTheme.colorScheme.onSecondaryContainer,
        )
        Spacer(Modifier.height(12.dp))
        Text(
            text = stringResource(R.string.home_card_connection),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Spacer(Modifier.height(2.dp))
        Text(
            text = stringResource(
                if (online) R.string.home_card_connection_online else R.string.home_card_connection_offline,
            ),
            style = MaterialTheme.typography.titleSmall,
            color = if (online) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = if (online) stringResource(R.string.home_score_summary, score, rttMs, lossPct) else "—",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun RootCard(root: RootState, onRecheck: () -> Unit, modifier: Modifier = Modifier) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.97f else 1f,
        animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMediumLow),
        label = "rootCardScale",
    )
    SquareCard(
        modifier = modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clickable(interactionSource = interaction, indication = null, onClick = onRecheck),
    ) {
        IdentityIcon(icon = R.drawable.ic_lock)
        Spacer(Modifier.height(12.dp))
        Text(
            text = stringResource(R.string.home_card_root),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Spacer(Modifier.height(2.dp))
        val (text, color) = when (root) {
            RootState.CHECKING -> R.string.home_root_checking to MaterialTheme.colorScheme.onSurfaceVariant
            RootState.GRANTED -> R.string.home_card_root_ok to MaterialTheme.colorScheme.primary
            RootState.MISSING -> R.string.home_card_root_missing to MaterialTheme.colorScheme.error
        }
        Text(
            text = stringResource(text),
            style = MaterialTheme.typography.titleSmall,
            color = color,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = stringResource(R.string.home_card_root_tap),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun SquareCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = modifier.aspectRatio(1f),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            content()
        }
    }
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
        IdentityIcon(icon = R.drawable.ic_phone)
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
