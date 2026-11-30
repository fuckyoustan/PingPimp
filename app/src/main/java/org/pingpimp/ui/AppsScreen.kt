package org.pingpimp.ui

import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.util.LruCache
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SplitButtonDefaults
import androidx.compose.material3.SplitButtonLayout
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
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
 * The User/System filter as an M3E split-button: the leading button shows
 * (and quickly toggles) the active scope, the trailing drop opens a menu with
 * both choices marked like the WebUI picker.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AppFilterSplitButton(
    showSystem: Boolean,
    onPick: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    var menuOpen by remember { mutableStateOf(false) }
    SplitButtonLayout(
        modifier = modifier,
        leadingButton = {
            SplitButtonDefaults.LeadingButton(onClick = { onPick(!showSystem) }) {
                Icon(
                    painter = painterResource(if (showSystem) R.drawable.ic_core else R.drawable.ic_android),
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.size(8.dp))
                Text(stringResource(if (showSystem) R.string.apps_system else R.string.apps_user))
            }
        },
        trailingButton = {
            SplitButtonDefaults.TrailingButton(
                checked = menuOpen,
                onCheckedChange = { menuOpen = it },
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_arrow_drop),
                    contentDescription = stringResource(R.string.apps_filter),
                )
            }
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.apps_user)) },
                    leadingIcon = { Icon(painterResource(R.drawable.ic_android), contentDescription = null) },
                    trailingIcon = { if (!showSystem) Icon(painterResource(R.drawable.ic_check), contentDescription = null) },
                    onClick = {
                        menuOpen = false
                        onPick(false)
                    },
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.apps_system)) },
                    leadingIcon = { Icon(painterResource(R.drawable.ic_core), contentDescription = null) },
                    trailingIcon = { if (showSystem) Icon(painterResource(R.drawable.ic_check), contentDescription = null) },
                    onClick = {
                        menuOpen = false
                        onPick(true)
                    },
                )
            }
        },
    )
}

@Composable
fun AppsScreen(vm: MainViewModel, pad: PaddingValues) {
    val apps by vm.apps.collectAsState()
    val appsLoaded by vm.appsLoaded.collectAsState()
    val config by vm.config.collectAsState()
    var query by rememberSaveable { mutableStateOf("") }
    var showSystem by rememberSaveable { mutableStateOf(false) }
    val shown = remember(apps, query, showSystem) {
        apps.filter {
            (showSystem || !it.system) &&
                (query.isBlank() || it.label.contains(query, true) || it.packageName.contains(query, true))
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
                AppFilterSplitButton(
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
                // AZenith group silhouette: 26dp outer corners, 4dp inner.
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
                        .clip(groupRowShape(index, shown.size, outer = 26.dp, inner = 4.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerLow),
                ) {
                    AppItemRow(app, config) { rule, on ->
                        vm.setAppRule(rule, app.packageName, on)
                    }
                }
            }
        }
    }
}

@Composable
private fun AppItemRow(
    app: AppEntry,
    config: TweakConfig,
    onRule: (AppRule, Boolean) -> Unit,
) {
    val blocked = app.packageName in config.isolated
    val boosted = app.packageName in config.boosted
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 12.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(modifier = Modifier.padding(end = 16.dp)) {
            AppIconImage(app, size = 60.dp)
        }
        Column(
            modifier = Modifier.weight(1f),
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
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = blocked,
                onClick = { onRule(AppRule.ISOLATE, !blocked) },
                label = { Text(stringResource(R.string.apps_block)) },
            )
            FilterChip(
                selected = boosted,
                onClick = { onRule(AppRule.BOOST, !boosted) },
                label = { Text(stringResource(R.string.apps_boost)) },
            )
        }
    }
}
