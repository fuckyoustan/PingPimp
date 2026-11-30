package org.pingpimp.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import org.pingpimp.BuildConfig
import org.pingpimp.MainViewModel
import org.pingpimp.R
import org.pingpimp.tweaks.BannerStore
import org.pingpimp.tweaks.Language
import org.pingpimp.tweaks.ThemeMode

/**
 * Settings. The Appearance section mirrors the WebUI: a custom banner with
 * Upload/Reset actions, the floating navigation bar toggle and dynamic color.
 * The language row follows the WebUI picker; the default is the system
 * language. The log section works like the WebUI: it only lists options, and
 * pressing Save writes the log file into the Download folder (or the app's
 * external storage on old Androids) — there is no realtime log viewer.
 */
@Composable
fun SettingsScreen(vm: MainViewModel, pad: PaddingValues) {
    val config by vm.config.collectAsState()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var langDialog by remember { mutableStateOf(false) }

    val bannerPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            scope.launch {
                val message = when (vm.setCustomBanner(context, uri, resolveImageExt(context, uri))) {
                    BannerStore.Result.OK -> context.getString(R.string.banner_updated)
                    BannerStore.Result.TOO_LARGE -> context.getString(R.string.banner_too_large)
                    BannerStore.Result.BAD_FORMAT -> context.getString(R.string.banner_bad_format)
                    BannerStore.Result.FAILED -> context.getString(R.string.banner_failed)
                }
                Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
            }
        }
    }

    LazyColumn(contentPadding = contentPadding(pad)) {
        item { SectionHeader(R.string.settings_theme) }
        item {
            SingleChoiceSegmentedButtonRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = ScreenMargin),
            ) {
                ThemeMode.entries.forEachIndexed { index, m ->
                    SegmentedButton(
                        selected = config.theme == m,
                        onClick = { vm.setTheme(m) },
                        shape = SegmentedButtonDefaults.itemShape(index = index, count = ThemeMode.entries.size),
                    ) {
                        Text(
                            stringResource(
                                when (m) {
                                    ThemeMode.SYSTEM -> R.string.theme_system
                                    ThemeMode.LIGHT -> R.string.theme_light
                                    ThemeMode.DARK -> R.string.theme_dark
                                },
                            ),
                        )
                    }
                }
            }
        }

        item { SectionHeader(R.string.settings_appearance) }
        item {
            GroupedCard(
                modifier = Modifier.padding(top = 8.dp, start = ScreenMargin, end = ScreenMargin),
                rows = listOf(
                    {
                        OptionRow(
                            title = R.string.settings_banner,
                            description = R.string.settings_banner_desc,
                            icon = R.drawable.ic_image,
                        )
                    },
                    {
                        BannerActions(
                            onUpload = { bannerPicker.launch("image/*") },
                            onReset = {
                                vm.resetCustomBanner(context)
                                Toast.makeText(context, context.getString(R.string.banner_reset_done), Toast.LENGTH_SHORT).show()
                            },
                        )
                    },
                    {
                        SwitchRow(R.string.settings_floating_nav, R.string.settings_floating_nav_desc, config.floatingNav, icon = R.drawable.ic_navbar) {
                            vm.setFloatingNav(it)
                        }
                    },
                    {
                        SwitchRow(R.string.settings_dynamic, null, config.dynamicColor, icon = R.drawable.ic_palette) {
                            vm.setDynamicColor(it)
                        }
                    },
                    {
                        SwitchRow(R.string.settings_background, R.string.settings_background_desc, config.runInBackground, icon = R.drawable.ic_power) {
                            vm.setRunInBackground(it)
                        }
                    },
                ),
            )
        }

        item { SectionHeader(R.string.settings_language) }
        item {
            GroupedCard(
                modifier = Modifier.padding(horizontal = ScreenMargin),
                rows = listOf {
                    OptionRow(
                        title = R.string.settings_language,
                        description = R.string.settings_language_desc,
                        icon = R.drawable.ic_translate,
                        onClick = { langDialog = true },
                        trailingContent = { Chevron() },
                    )
                },
            )
        }

        item { SectionHeader(R.string.settings_log) }
        item {
            GroupedCard(
                modifier = Modifier.padding(horizontal = ScreenMargin),
                rows = listOf(
                    {
                        OptionRow(
                            title = R.string.log_save,
                            description = R.string.log_save_desc,
                            icon = R.drawable.ic_save,
                            onClick = {
                                scope.launch {
                                    val path = vm.saveLog(context)
                                    val message = path?.let { context.getString(R.string.log_saved_to, it) }
                                        ?: context.getString(R.string.log_save_failed)
                                    Toast.makeText(context, message, Toast.LENGTH_LONG).show()
                                }
                            },
                            trailingContent = { Chevron() },
                        )
                    },
                    {
                        OptionRow(
                            title = R.string.log_share,
                            description = R.string.log_share_desc,
                            icon = R.drawable.ic_share,
                            onClick = {
                                val send = Intent(Intent.ACTION_SEND)
                                    .setType("text/plain")
                                    .putExtra(Intent.EXTRA_TEXT, vm.exportLog().takeLast(100_000))
                                context.startActivity(Intent.createChooser(send, null))
                            },
                            trailingContent = { Chevron() },
                        )
                    },
                    {
                        OptionRow(
                            title = R.string.log_clear_row,
                            description = R.string.log_clear_desc,
                            icon = R.drawable.ic_delete,
                            onClick = {
                                vm.clearLog()
                                Toast.makeText(context, context.getString(R.string.log_cleared), Toast.LENGTH_SHORT).show()
                            },
                            trailingContent = { Chevron() },
                        )
                    },
                ),
            )
        }

        item { SectionHeader(R.string.settings_about) }
        item {
            GroupedCard(
                modifier = Modifier.padding(horizontal = ScreenMargin),
                rows = listOf {
                    GroupedRow(
                        leadingContent = {
                            TonalIcon(
                                R.drawable.ic_launcher_foreground,
                                container = MaterialTheme.colorScheme.primaryContainer,
                                content = MaterialTheme.colorScheme.onPrimaryContainer,
                            )
                        },
                        headlineContent = { Text(stringResource(R.string.about_text, BuildConfig.VERSION_NAME)) },
                    )
                },
            )
        }
    }

    if (langDialog) {
        LanguageDialog(
            current = config.language,
            onDismiss = { langDialog = false },
            onPick = { tag ->
                langDialog = false
                if (tag != config.language) {
                    vm.setLanguage(tag)
                    // API 33+: the system recreates the activity itself.
                    if (Build.VERSION.SDK_INT < 33) (context as? Activity)?.recreate()
                }
            },
        )
    }
}

/** The WebUI `pp-banner-actions` row: Upload and Reset side by side. */
@Composable
private fun BannerActions(onUpload: () -> Unit, onReset: () -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 20.dp, end = 20.dp, top = 2.dp, bottom = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        FilledTonalButton(
            onClick = onUpload,
            modifier = Modifier
                .weight(1f)
                .height(44.dp),
        ) {
            Icon(painterResource(R.drawable.ic_upload), contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.size(8.dp))
            Text(stringResource(R.string.banner_upload))
        }
        FilledTonalButton(
            onClick = onReset,
            modifier = Modifier
                .weight(1f)
                .height(44.dp),
        ) {
            Icon(painterResource(R.drawable.ic_delete), contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.size(8.dp))
            Text(stringResource(R.string.banner_reset))
        }
    }
}

/** The WebUI language picker: one row per option with a check on the active one. */
@Composable
private fun LanguageDialog(current: String, onDismiss: () -> Unit, onPick: (String) -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.language_title)) },
        text = {
            Column {
                Language.OPTIONS.forEach { tag ->
                    val label = when (tag) {
                        Language.SYSTEM -> stringResource(R.string.language_system)
                        "en" -> stringResource(R.string.language_en)
                        "id" -> stringResource(R.string.language_id)
                        else -> tag
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { onPick(tag) }
                            .padding(vertical = 12.dp, horizontal = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f),
                        )
                        if (tag == current) {
                            Icon(
                                painter = painterResource(R.drawable.ic_check),
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        },
    )
}

/** File extension for a picked image: from the MIME type, else the file name. */
private fun resolveImageExt(context: Context, uri: Uri): String? {
    val mime = runCatching { context.contentResolver.getType(uri) }.getOrNull()
    return when (mime) {
        "image/png" -> "png"
        "image/jpeg" -> "jpg"
        "image/webp" -> "webp"
        "image/gif" -> "gif"
        else -> uri.lastPathSegment
            ?.substringAfterLast('.', "")
            ?.lowercase()
            ?.takeIf { it in BannerStore.EXTENSIONS }
    }
}
