package org.pingpimp.ui

import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.util.LruCache
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.pingpimp.AppEntry
import org.pingpimp.MainViewModel
import org.pingpimp.R
import org.pingpimp.tweaks.AppRule
import org.pingpimp.tweaks.TweakConfig
import java.util.Locale

/**
 * Icon cache in the AZenith style: PackageManager drawables are rasterized
 * once per package at the requested pixel size and kept in an LruCache, so
 * scrolling the app list never reloads icons.
 */
object AppIconCache {
    private val cache = LruCache<String, ImageBitmap>(150)

    fun get(packageName: String): ImageBitmap? = synchronized(cache) { cache.get(packageName) }

    fun clear() = synchronized(cache) { cache.evictAll() }

    suspend fun loadIcon(pm: PackageManager, appInfo: ApplicationInfo, targetSizePx: Int): ImageBitmap =
        withContext(Dispatchers.IO) {
            get(appInfo.packageName)?.let { return@withContext it }
            val drawable = try {
                appInfo.loadIcon(pm) ?: pm.defaultActivityIcon
            } catch (e: Exception) {
                pm.defaultActivityIcon
            }
            val bitmap = Bitmap.createBitmap(targetSizePx, targetSizePx, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            drawable.setBounds(0, 0, targetSizePx, targetSizePx)
            drawable.draw(canvas)
            val imageBitmap = bitmap.asImageBitmap()
            synchronized(cache) {
                cache.put(appInfo.packageName, imageBitmap)
            }
            imageBitmap
        }
}

/** The app icon, crossfading in over a tonal placeholder once decoded. */
@Composable
fun AppIconImage(entry: AppEntry, size: Dp = 60.dp) {
    val context = LocalContext.current
    val pm = context.packageManager
    val density = LocalDensity.current
    val targetSizePx = remember(size, density) {
        with(density) { size.roundToPx() }
    }
    var appBitmap by remember(entry.packageName) {
        mutableStateOf(AppIconCache.get(entry.packageName))
    }
    LaunchedEffect(entry.packageName, targetSizePx) {
        if (appBitmap == null) {
            entry.info?.let { info ->
                try {
                    appBitmap = AppIconCache.loadIcon(pm, info, targetSizePx)
                } catch (e: Exception) {
                    e.printStackTrace()
                }
            }
        }
    }
    Box(modifier = Modifier.size(size)) {
        Crossfade(
            targetState = appBitmap,
            animationSpec = tween(durationMillis = 200),
            label = "IconFade",
        ) { icon ->
            if (icon == null) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .clip(RoundedCornerShape(8.dp))
                        .background(MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.5f)),
                )
            } else {
                Image(
                    bitmap = icon,
                    contentDescription = entry.label,
                    modifier = Modifier
                        .fillMaxSize()
                        .clip(RoundedCornerShape(8.dp)),
                )
            }
        }
    }
}

/** A status chip under the package name, in the AZenith list style. */
@Composable
private fun LabelText(text: String, color: Color) {
    Surface(
        color = color.copy(alpha = 0.1f),
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.padding(end = 6.dp),
    ) {
        Text(
            text = text,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
            fontSize = 9.sp,
            fontWeight = FontWeight.ExtraBold,
            color = color,
        )
    }
}

/**
 * The System/User filter as the WebUI module-tab pair (its Zygisk / Native
 * buttons): two 48dp segments 6dp apart, each filling half the row. The flat
 * surface-container-high tab carries the 26dp outer / 16dp inner silhouette,
 * the active side fills with the primary color and springs its check in
 * ahead of the label.
 */
@Composable
private fun AppFilterButtons(
    showSystem: Boolean,
    onPick: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        SegmentTabButton(
            text = stringResource(R.string.apps_user),
            selected = !showSystem,
            onClick = { if (showSystem) onPick(false) },
            side = SegmentSide.FIRST,
            modifier = Modifier.weight(1f),
        )
        SegmentTabButton(
            text = stringResource(R.string.apps_system),
            selected = showSystem,
            onClick = { if (!showSystem) onPick(true) },
            side = SegmentSide.LAST,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
fun AppsScreen(vm: MainViewModel, pad: PaddingValues) {
    val apps by vm.apps.collectAsState()
    val appsLoaded by vm.appsLoaded.collectAsState()
    val config by vm.config.collectAsState()
    var query by rememberSaveable { mutableStateOf("") }
    var showSystem by rememberSaveable { mutableStateOf(false) }
    // The AZenith pattern: rows are plain list items, and the isolate/boost
    // actions only exist for the one app the user has tapped open.
    var expandedPkg by rememberSaveable { mutableStateOf<String?>(null) }
    // AZenith's search keys: the label and package are folded once at load
    // (see [org.pingpimp.AppEntry]), so the per-keystroke filter never
    // lowercases the whole list again.
    val shown = remember(apps, query, showSystem) {
        val folded = query.trim().lowercase(Locale.getDefault())
        apps.filter {
            (showSystem || !it.system) &&
                (folded.isBlank() ||
                    it.searchLabel.contains(folded) || it.searchPackage.contains(folded))
        }
    }

    LazyColumn(
        contentPadding = PaddingValues(
            top = pad.calculateTopPadding() + 8.dp,
            bottom = pad.calculateBottomPadding() + 24.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = ScreenMargin)
                    .padding(bottom = 6.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                // M3E search: stadium-shaped, container-filled, leading icon,
                // placeholder hint (WebUI --shape-search: 100px).
                TextField(
                    value = query,
                    onValueChange = { query = it },
                    singleLine = true,
                    shape = RoundedCornerShape(percent = 50),
                    colors = TextFieldDefaults.colors(
                        focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        focusedIndicatorColor = Color.Transparent,
                        unfocusedIndicatorColor = Color.Transparent,
                        disabledIndicatorColor = Color.Transparent,
                    ),
                    leadingIcon = { Icon(painterResource(R.drawable.ic_search), contentDescription = null) },
                    placeholder = { Text(stringResource(R.string.apps_search)) },
                    modifier = Modifier.fillMaxWidth(),
                )
                AppFilterButtons(
                    showSystem = showSystem,
                    onPick = { showSystem = it },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
        if (!appsLoaded) {
            item { LoadingBox(label = R.string.apps_loading) }
        } else if (shown.isEmpty()) {
            item {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 96.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = stringResource(R.string.apps_no_apps),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        } else {
            itemsIndexed(shown, key = { _, app -> app.packageName }) { index, app ->
                // WebUI group silhouette: 28dp outer corners, 7dp inner.
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = ScreenMargin)
                        .animateItem(
                            placementSpec = spring(
                                dampingRatio = Spring.DampingRatioLowBouncy,
                                stiffness = Spring.StiffnessLow,
                            ),
                        )
                        .clip(groupRowShape(index, shown.size))
                        .background(MaterialTheme.colorScheme.surfaceContainer),
                ) {
                    AppItemRow(
                        app = app,
                        config = config,
                        expanded = expandedPkg == app.packageName,
                        onToggle = {
                            expandedPkg = if (expandedPkg == app.packageName) null else app.packageName
                        },
                    ) { rule, on ->
                        vm.setAppRule(rule, app.packageName, on)
                    }
                }
            }
        }
    }
}

/**
 * One app row in the AZenith list style: 60dp icon, a bold label, the package
 * name, and the status chips — no inline action controls. Tapping the row
 * expands it with the M3E emphasized expand motion and only then shows the
 * isolate/boost actions, the way AZenith keeps its rows clean until an app
 * is actually selected.
 */
@Composable
private fun AppItemRow(
    app: AppEntry,
    config: TweakConfig,
    expanded: Boolean,
    onToggle: () -> Unit,
    onRule: (AppRule, Boolean) -> Unit,
) {
    val blocked = app.packageName in config.isolated
    val boosted = app.packageName in config.boosted
    Column {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onToggle)
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(modifier = Modifier.padding(end = 16.dp)) {
                AppIconImage(app, size = 60.dp)
            }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(vertical = 8.dp),
            ) {
                Text(
                    text = app.label,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = app.packageName,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.outline,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(modifier = Modifier.padding(top = 4.dp)) {
                    if (app.system) {
                        LabelText(stringResource(R.string.apps_label_system), MaterialTheme.colorScheme.secondary)
                    }
                    if (blocked) {
                        LabelText(stringResource(R.string.apps_label_blocked), MaterialTheme.colorScheme.error)
                    }
                    if (boosted) {
                        LabelText(stringResource(R.string.apps_label_boosted), MaterialTheme.colorScheme.primary)
                    }
                }
            }
            // The expand affordance: the chevron swings 180° with a spring when
            // the row opens, and settles back pointing down when it closes.
            val chevronAngle by animateFloatAsState(
                targetValue = if (expanded) 180f else 0f,
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioMediumBouncy,
                    stiffness = Spring.StiffnessMedium,
                ),
                label = "expandChevron",
            )
            Icon(
                painter = painterResource(R.drawable.ic_arrow),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .padding(start = 8.dp)
                    .size(20.dp)
                    .graphicsLayer { rotationZ = chevronAngle },
            )
        }
        // Isolate/boost appear only after the row is tapped open.
        AnimatedVisibility(
            visible = expanded,
            enter = fadeIn(tween(Motion.DurationMedium2, easing = Motion.EmphasizedDecelerate)) +
                expandVertically(tween(Motion.DurationMedium2, easing = Motion.EmphasizedDecelerate)),
            exit = fadeOut(tween(Motion.DurationShort4, easing = Motion.EmphasizedAccelerate)) +
                shrinkVertically(tween(Motion.DurationShort4, easing = Motion.EmphasizedAccelerate)),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 16.dp, bottom = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                MorphToggleButton(
                    text = stringResource(R.string.apps_block),
                    icon = R.drawable.ic_close,
                    selected = blocked,
                    onClick = { onRule(AppRule.ISOLATE, !blocked) },
                    modifier = Modifier.weight(1f),
                )
                MorphToggleButton(
                    text = stringResource(R.string.apps_boost),
                    icon = R.drawable.ic_bolt,
                    selected = boosted,
                    onClick = { onRule(AppRule.BOOST, !boosted) },
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}
